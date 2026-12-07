package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.IdUtil;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.security.component.PermissionService;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.dto.MesOutsourceTransferDTO.Action;
import com.kitex.mom.mes.dto.MesOutsourceTransferDTO.Board;
import com.kitex.mom.mes.dto.MesOutsourceTransferDTO.Closed;
import com.kitex.mom.mes.dto.MesOutsourceTransferDTO.Command;
import com.kitex.mom.mes.dto.MesOutsourceTransferDTO.Entry;
import com.kitex.mom.mes.dto.MesOutsourceTransferDTO.Reply;
import com.kitex.mom.mes.dto.MesOutsourceTransferDTO.Site;
import com.kitex.mom.mes.dto.MesOutsourceTransferDTO.Target;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.mapper.MesProduceTaskMapper;
import com.kitex.mom.mes.mapper.MesOutsourceTransferStore;
import com.kitex.mom.mes.mapper.MesOutsourceTransferStore.Saved;
import com.kitex.mom.mes.mapper.MesTaskArrangeMapper;
import com.kitex.mom.mes.mapper.MesTaskMapper;
import com.kitex.mom.mes.util.MesFrozenExecutionGraph;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.Source;
import lombok.RequiredArgsConstructor;
import org.postgresql.util.PSQLException;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/** 保持原签收实物身份，沿实际冻结后继办理交接、签收以及原路退回。 */
@Service
@RequiredArgsConstructor
public class MesOutsourceTransferService {

	private static final String REQUEST_NAMESPACE = "MES_OUTSOURCE_TRANSFER_520";
	private static final Set<String> ARRANGEMENT_STATES = Set.of("UN_RECEIVE", "RECEIVE", "PRODUCT", "PAUSE");
	private static final Set<String> LOCAL_APS_RESOURCES = Set.of("STATION", "LINE", "WORKSHOP");

	private final MesActualFactoryAccessService access;
	private final PermissionService permissions;
	private final MesOutsourceOriginService origins;
	private final MesExecutionNodeReader nodes;
	private final MesDispatchWorksites worksites;
	private final MesTaskMapper orders;
	private final MesProduceTaskMapper operations;
	private final MesTaskArrangeMapper arrangements;
	private final MesOutsourceTransferStore transfers;
	private final MesPhysicalTransformCodec codec;

	/**
	 * 按一个读取快照组织确认原件、当前后继派工和历史出入，数据库在提交时重新核对实际资格。
	 *
	 * @param operationCode 当前工厂原委外工序任务号
	 * @return 可选原件、接收目标及原动作账
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Board board(String operationCode) {
		var origin = origin(operationCode);
		var source = origin.source();
		transfers.requireReady();
		var targets = origin.active() ? targets(source) : List.<Target>of();
		return new Board(transfers.originals(source, origin.active(), !targets.isEmpty()), targets,
				transfers.events(source));
	}

	/**
	 * 先读原请求，再在原工单锁内验真实位置与数量。已确认失败的业务动作永久保留原号。
	 *
	 * @param command 实际复扫原文及指定动作
	 * @return 原生库存流水已登记的凭证，或已封存的未成交回执
	 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public Reply apply(Command command) {
		validate(command);
		authorize(command.action());
		String factory = access.require("write");
		var actor = SecurityUtils.getUser();
		long tenant = actor.getTenantId();
		String username = codec.code(actor.getUsername(), "实际办理账号", 100);
		transfers.requireReady();
		transfers.lockRequest(tenant, factory, command.requestId());
		var saved = transfers.byRequest(tenant, factory, command.requestId());
		if (saved != null) {
			return replay(saved, command, actor.getId(), username);
		}
		String bodyHash = fingerprint(command);
		var denial = transfers.denied(tenant, factory, command.requestId());
		if (denial != null) {
			require(denial.actorId() == actor.getId() && username.equals(denial.actorCode())
						&& bodyHash.equals(denial.bodyHash()),
					"原请求号已封存，本次人员、工序或原正文不同");
			return closed(command, denial.message());
		}

		// 无原回执时才读取现行工序。归档和后续改派不影响经实名核验的原号回读。
		var source = origin(command.operationCode()).source();
		require(factory.equals(source.factoryCode()) && Long.toString(tenant).equals(source.tenantId()),
				"本次办理组织与原委外工序不一致");
		long eventId = IdUtil.getSnowflakeNextId();
		long flowId = IdUtil.getSnowflakeNextId();
		var transaction = TransactionAspectSupport.currentTransactionStatus();
		// 原号锁在保存点之前取得。业务失败回滚库存及流水后，仍可用同一原号登记未成交凭证。
		var attempt = transaction.createSavepoint();
		try {
			transfers.post(source, eventId, flowId, command, actor.getId(), username);
		}
		catch (DataAccessException exception) {
			String message = businessRejection(exception);
			if (message == null) {
				throw exception;
			}
			transaction.rollbackToSavepoint(attempt);
			transaction.releaseSavepoint(attempt);
			transfers.close(source, command.requestId(), actor.getId(), username, bodyHash, message);
			return closed(command, message);
		}
		transaction.releaseSavepoint(attempt);
		var recorded = transfers.byRequest(tenant, factory, command.requestId());
		require(recorded != null && Long.toString(eventId).equals(recorded.entry().id()), "委外转序原账回读失败，整笔回滚");
		return replay(recorded, command, actor.getId(), username);
	}

	/** 下游只列原冻结直接后继的实际派工，避免以同名工序或未下达线路作为投递目标。 */
	private List<Target> targets(Source source) {
		long tenant = codec.id(source.tenantId());
		var actual = operations.selectOne(Wrappers.<MesProduceTaskEntity>lambdaQuery()
				.eq(MesProduceTaskEntity::getId, codec.id(source.operationId()))
				.eq(MesProduceTaskEntity::getTenantId, tenant)
				.eq(MesProduceTaskEntity::getFactoryCode, source.factoryCode())
				.eq(MesProduceTaskEntity::getTaskCode, source.taskCode())
				.eq(MesProduceTaskEntity::getCode, source.operationCode()));
		require(actual != null, "未找到同一工单的实际委外工序");
		var graph = nodes.readGraphs(tenant, source.factoryCode(), List.of(source.taskCode())).get(source.taskCode());
		var successors = graph.successors(actual).stream().filter(this::localOperation)
				.collect(Collectors.toMap(MesProduceTaskEntity::getCode, Function.identity()));
		if (successors.isEmpty()) {
			return List.of();
		}
		var rows = arrangements.selectList(Wrappers.<MesTaskArrangeEntity>lambdaQuery()
				.eq(MesTaskArrangeEntity::getTenantId, tenant)
				.eq(MesTaskArrangeEntity::getFactoryCode, source.factoryCode())
				.eq(MesTaskArrangeEntity::getTaskCode, source.taskCode())
				.in(MesTaskArrangeEntity::getProduceTaskCode, successors.keySet())
				.in(MesTaskArrangeEntity::getStatus, ARRANGEMENT_STATES)
				.orderByAsc(MesTaskArrangeEntity::getCode));
		if (rows.isEmpty()) {
			return List.of();
		}
		var order = orders.selectOne(Wrappers.<MesTaskEntity>lambdaQuery()
				.eq(MesTaskEntity::getId, codec.id(source.taskId()))
				.eq(MesTaskEntity::getTenantId, tenant)
				.eq(MesTaskEntity::getFactoryCode, source.factoryCode())
				.eq(MesTaskEntity::getCode, source.taskCode()));
		require(order != null, "未找到同厂的原生产工单");
		var catalog = worksites.load(order);
		var eligible = successors.values().stream().collect(Collectors.toMap(MesProduceTaskEntity::getCode,
				operation -> worksites.eligible(catalog, operation).stream()
						.filter(site -> site.name() != null && !site.name().isBlank())
						.map(site -> new Site(site.code(), site.name())).toList()));
		var targets = new ArrayList<Target>();
		for (var arrange : rows) {
			var operation = successors.get(arrange.getProduceTaskCode());
			MesFrozenExecutionGraph.assertArrangement(operation, arrange);
			var sites = sites(arrange, eligible.get(operation.getCode()));
			if (!sites.isEmpty()) {
				targets.add(new Target(arrange.getId().toString(), arrange.getCode(), operation.getCode(),
						operation.getRouteName(), operation.getSourceRouteNodeCode(), sites));
			}
		}
		return List.copyOf(targets);
	}

	private boolean localOperation(MesProduceTaskEntity operation) {
		String snapshot = operation.getApsOperationSnapshot();
		return ARRANGEMENT_STATES.contains(Objects.toString(operation.getStatus(), ""))
				&& snapshot != null && !snapshot.isBlank()
				&& LOCAL_APS_RESOURCES.contains(JSONUtil.parseObj(snapshot).getStr("resourceType", ""));
	}

	/** 已实际接收的派工只能使用已定工位；未接收时沿已选计划点或该派工的工位范围。 */
	private static List<Site> sites(MesTaskArrangeEntity arrange, List<Site> active) {
		String preferred = arrange.getActualWorksiteCode();
		if (preferred == null || preferred.isBlank()) {
			preferred = arrange.getPlannedWorksiteCode();
		}
		String selected = preferred;
		var configured = Arrays.stream(Objects.toString(arrange.getWorksiteCodes(), "").split(","))
				.map(String::trim).filter(code -> !code.isEmpty()).collect(Collectors.toSet());
		return active.stream().filter(site -> configured.contains(site.code()))
				.filter(site -> selected == null || selected.isBlank() || selected.equals(site.code())).toList();
	}

	private MesOutsourceOriginService.Origin origin(String operationCode) {
		return origins.byCode(operationCode).orElseThrow(() -> new CheckedException("请选择实际 APS 委外工序"));
	}

	private void validate(Command command) {
		require(command != null && command.action() != null, "请选择实际转序动作");
		codec.code(command.requestId(), "转序原请求号", 100);
		codec.code(command.operationCode(), "原委外工序任务号", 100);
		codec.id(command.resultId());
		codec.code(command.scannedCode(), "现场实物码或原仓库出库单号", 200);
		if (command.action() == Action.DISPATCH) {
			require(command.transferId() == null, "新发出请使用原委外实绩确认，不填交接主键");
			codec.id(command.targetArrangeId());
			codec.code(command.targetSiteCode(), "实际目标工位码", 100);
		}
		else {
			codec.id(command.transferId());
			require(command.targetArrangeId() == null && command.targetSiteCode() == null, "后续办理沿原发出目标");
		}
		if (command.action() == Action.RECEIVE || command.action() == Action.RECEIVE_RETURN) {
			codec.code(command.observedSiteCode(), "实际签收工位扫码", 100);
		}
		else {
			require(command.observedSiteCode() == null, "仅签收动作提交现场接收工位码");
		}
		if (command.action() == Action.START_RETURN) {
			codec.code(command.reason(), "退回现场原因", 500);
		}
		else {
			require(command.reason() == null, "仅发起退回须填写办理原因");
		}
	}

	private void authorize(Action action) {
		String permission = switch (action) {
			case DISPATCH -> "mes_wipTransfer_dispatch";
			case RECEIVE -> "mes_wipTransfer_receive";
			case START_RETURN -> "mes_wipTransfer_request_return";
			case RECEIVE_RETURN -> "mes_wipTransfer_receive_return";
		};
		require(permissions.hasPermission(permission), "当前账号没有本次委外实物转序的岗位权限");
	}

	/** 已记账的原回执保留首次人员和指令。服务器派生的后继位置也参与发出回放核对。 */
	private Entry replay(Saved saved, Command command, long actorId, String username) {
		var entry = saved.entry();
		boolean original = command.action() == Action.DISPATCH
				? entry.id().equals(entry.transferId()) && command.targetArrangeId().equals(entry.arrangeId())
						&& command.targetSiteCode().equals(entry.targetSiteCode())
				: command.transferId().equals(entry.transferId());
		require(original && saved.actorId() == actorId && username.equals(entry.actor())
					&& command.operationCode().equals(saved.operationCode()) && command.resultId().equals(entry.resultId())
					&& command.action() == entry.action() && command.scannedCode().equals(saved.scannedCode())
					&& Objects.equals(command.observedSiteCode(), entry.observedSiteCode())
					&& Objects.equals(command.reason(), entry.reason()),
				"原请求号已办理，本次人员、原件或动作正文不同");
		return entry;
	}

	private String fingerprint(Command command) {
		var body = List.of(command.requestId(), command.operationCode(), command.resultId(), command.action().name(),
				Objects.toString(command.transferId(), ""), Objects.toString(command.targetArrangeId(), ""),
				Objects.toString(command.targetSiteCode(), ""), command.scannedCode(),
				Objects.toString(command.observedSiteCode(), ""), Objects.toString(command.reason(), ""));
		return codec.fingerprint(REQUEST_NAMESPACE, JSONUtil.toJsonStr(body));
	}

	private static Closed closed(Command command, String message) {
		return new Closed("CLOSED_UNACCEPTED", command.requestId(), command.operationCode(), command.resultId(),
				command.action(), message);
	}

	/** 只封存本节确定未结算的业务拒绝。锁冲突、连接异常和未知结果继续沿原号核对。 */
	private static String businessRejection(DataAccessException exception) {
		if (!(exception.getMostSpecificCause() instanceof PSQLException sql)
				|| !("23514".equals(sql.getSQLState()) || "23505".equals(sql.getSQLState()))
				|| sql.getServerErrorMessage() == null) {
			return null;
		}
		// PostgreSQL 的严重级别会随 lc_messages 变化，以原业务消息字段识别本节拒绝。
		String message = sql.getServerErrorMessage().getMessage();
		return message != null && message.startsWith("520 ") && message.length() > 4 && message.length() <= 504
				? message.substring(4) : null;
	}
}
