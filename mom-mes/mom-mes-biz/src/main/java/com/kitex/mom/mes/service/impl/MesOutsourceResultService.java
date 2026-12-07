package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.IdUtil;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.security.component.PermissionService;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.dto.MesOutsourceResultDTO.Action;
import com.kitex.mom.mes.dto.MesOutsourceResultDTO.Board;
import com.kitex.mom.mes.dto.MesOutsourceResultDTO.Closed;
import com.kitex.mom.mes.dto.MesOutsourceResultDTO.Command;
import com.kitex.mom.mes.dto.MesOutsourceResultDTO.Entry;
import com.kitex.mom.mes.dto.MesOutsourceResultDTO.Reply;
import com.kitex.mom.mes.dto.MesOutsourceResultDTO.Successor;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import com.kitex.mom.mes.mapper.MesOutsourceCustodyLedger;
import com.kitex.mom.mes.mapper.MesOutsourceResultStore;
import com.kitex.mom.mes.mapper.MesOutsourceResultStore.Saved;
import com.kitex.mom.mes.mapper.MesProduceTaskMapper;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.Source;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/** 沿实际签收登记供应商产出并确认原 MES 工序实绩，通过异岗流程冲减本次实绩。 */
@Service
@RequiredArgsConstructor
public class MesOutsourceResultService {

	private final MesActualFactoryAccessService access;
	private final PermissionService permissions;
	private final MesOutsourceOriginService origins;
	private final MesProductionTaskMutex taskMutex;
	private final MesExecutionNodeReader nodes;
	private final MesProduceTaskMapper operations;
	private final MesOutsourceCustodyLedger custody;
	private final MesOutsourceResultStore results;
	private final MesPhysicalTransformCodec codec;

	/**
	 * @param operationCode 原实际委外工序任务号
	 * @return 同一读取快照的工序实绩、直接后继和原件动作
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Board board(String operationCode) {
		var source = source(operationCode);
		results.requireReady();
		var operation = operation(source);
		var graph = nodes.readGraphs(codec.id(source.tenantId()), source.factoryCode(), List.of(source.taskCode()))
				.get(source.taskCode());
		var next = graph.successors(operation).stream()
				.map(item -> new Successor(item.getCode(), item.getRouteName(), item.getSourceRouteNodeCode())).toList();
		var completed = Objects.requireNonNullElse(operation.getCompleteNum(), BigDecimal.ZERO);
		var events = results.entries(source);
		String unit = events.isEmpty() ? null : events.get(0).unit();
		require(events.stream().allMatch(event -> Objects.equals(unit, event.unit())), "原委外实绩的计量单位不一致");
		return new Board(source.quantity(), codec.amount(completed), unit, operation.getStatus(), next, events);
	}

	/**
	 * 同一份实际签收由有权岗位确认或办理冲销。原号先回读，后续单据状态变化不影响原回执。
	 *
	 * @param command 当前工序、实际签收及原动作正文
	 * @return 同事务成交的业务凭证或已永久封存的未受理回执
	 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public Reply apply(Command command) {
		validate(command);
		authorize(command.action());
		String factory = access.require("write");
		var actor = SecurityUtils.getUser();
		String username = codec.code(actor.getUsername(), "实际办理账号", 100);
		String name = actor.getName() == null || actor.getName().isBlank() ? username : actor.getName();
		codec.code(name, "实际办理人员", 100);
		var source = source(command.operationCode());
		require(factory.equals(source.factoryCode()), "当前工厂与原委外工序不一致");
		results.requireReady();
		results.lockRequest(codec.id(source.tenantId()), command.requestId());
		var saved = results.byRequest(source, command.requestId());
		if (saved != null) {
			return replay(saved, source, command, actor.getId(), username);
		}
		String hash = bodyHash(command);
		var denial = results.denied(source, command.requestId());
		if (denial != null) {
			require(denial.actorId() == actor.getId() && username.equals(denial.actor())
							&& source.operationId().equals(denial.operationId()) && hash.equals(denial.bodyHash()),
					"原请求号已封存，本次人员、工序或原正文不一致");
			return closed(command, denial.message());
		}

		taskMutex.lock(source.taskCode());
		var locked = source(command.operationCode());
		require(locked.equals(source), "原委外工序已变化，请刷新后按原号核对");
		var original = custody.byId(locked, codec.id(command.custodyId()));
		if (original == null || !locked.operationId().equals(original.operationId())
				|| !locked.operationCode().equals(original.operationCode())) {
			return close(locked, command, actor.getId(), username, hash, "所选签收记录不属于当前委外工序");
		}
		if (command.action() == Action.CONFIRM && !command.scannedCode().equals(original.scannedCode())) {
			return close(locked, command, actor.getId(), username, hash, "扫描标识与原签收不一致");
		}

		long id = IdUtil.getSnowflakeNextId();
		var transaction = TransactionAspectSupport.currentTransactionStatus();
		// 先保留原请求与工单互斥，再开始可能被业务守卫拒绝的写入。
		var attempt = transaction.createSavepoint();
		try {
			results.insert(locked, id, command, actor.getId(), username, name);
		}
		catch (DataAccessException exception) {
			String reason = businessRejection(exception);
			if (reason == null) {
				throw exception;
			}
			transaction.rollbackToSavepoint(attempt);
			transaction.releaseSavepoint(attempt);
			return close(locked, command, actor.getId(), username, hash, reason);
		}
		transaction.releaseSavepoint(attempt);
		var recorded = results.byRequest(locked, command.requestId());
		require(recorded != null && Long.toString(id).equals(recorded.entry().id()), "委外实绩已写入但未能核对原凭证");
		return replay(recorded, locked, command, actor.getId(), username);
	}

	private void validate(Command command) {
		require(command != null && command.action() != null, "请选择实际委外实绩动作");
		codec.code(command.requestId(), "原请求号", 100);
		codec.code(command.operationCode(), "原委外工序任务号", 100);
		codec.id(command.custodyId());
		if (command.action() == Action.CONFIRM) {
			require(command.originalId() == null && command.applicationId() == null && command.reason() == null,
					"委外确认须按实际签收原件办理");
			codec.code(command.scannedCode(), "原实物码或出库单号", 200);
			return;
		}
		codec.id(command.originalId());
		if (command.action() == Action.APPLY) {
			require(command.applicationId() == null, "提交冲销时请选择原确认");
		}
		else {
			codec.id(command.applicationId());
		}
		require(command.scannedCode() == null, "冲销动作沿原确认，扫描标识已由确认记录留存");
		codec.code(command.reason(), "实际处理原因", 500);
	}

	private void authorize(Action action) {
		boolean allowed = switch (action) {
			case CONFIRM -> permissions.hasPermission("mesTaskReport:report", "mesStationPass:report")
					&& permissions.hasPermission("mes_materialReceipt_view", "mes_materialReceipt_receive");
			case APPLY, WITHDRAW -> permissions.hasPermission("mesTaskReportReverse:apply");
			case APPROVE, REJECT -> permissions.hasPermission("mesTaskReportReverse:review");
		};
		require(allowed, "当前账号没有本次委外实绩办理权限");
	}

	private Entry replay(Saved saved, Source source, Command command, long actorId, String actor) {
		var entry = saved.entry();
		require(saved.actorId() == actorId && actor.equals(entry.actor())
						&& source.operationId().equals(saved.operationId()) && command.operationCode().equals(saved.operationCode())
						&& command.custodyId().equals(entry.custodyId()) && command.action() == entry.action()
						&& Objects.equals(command.originalId(), entry.originalId())
						&& Objects.equals(command.applicationId(), entry.applicationId())
						&& Objects.equals(command.scannedCode(), saved.scannedCode())
						&& Objects.equals(command.reason(), entry.reason()),
				"原请求号的人员、工序或动作正文与首次提交不一致");
		return entry;
	}

	private Source source(String code) {
		return origins.byCode(code).orElseThrow(() -> new CheckedException("请选择实际 APS 委外工序")).source();
	}

	private MesProduceTaskEntity operation(Source source) {
		var operation = operations.selectOne(Wrappers.<MesProduceTaskEntity>lambdaQuery()
				.eq(MesProduceTaskEntity::getTenantId, codec.id(source.tenantId()))
				.eq(MesProduceTaskEntity::getFactoryCode, source.factoryCode())
				.eq(MesProduceTaskEntity::getTaskCode, source.taskCode())
				.eq(MesProduceTaskEntity::getCode, source.operationCode())
				.eq(MesProduceTaskEntity::getId, codec.id(source.operationId())));
		require(operation != null, "未找到同一工单的实际委外工序");
		return operation;
	}

	private String bodyHash(Command command) {
		var scope = List.of(command.requestId(), command.operationCode(), command.action().name(), command.custodyId(),
				Objects.toString(command.originalId(), ""), Objects.toString(command.applicationId(), ""),
				Objects.toString(command.scannedCode(), ""), Objects.toString(command.reason(), ""));
		return codec.fingerprint("MES_OUTSOURCE_PRODUCTION_519", JSONUtil.toJsonStr(scope));
	}

	private Closed close(Source source, Command command, long actorId, String actor, String bodyHash, String reason) {
		results.close(source, command.requestId(), actorId, actor, bodyHash, reason);
		return closed(command, reason);
	}

	private Closed closed(Command command, String reason) {
		return new Closed("CLOSED_UNACCEPTED", command.requestId(), command.operationCode(), command.custodyId(),
				command.action(), reason);
	}

	/** 仅可确认回滚的本业务守卫拒绝可以永久封存。连接、并发锁或未知响应保留原号。 */
	private String businessRejection(DataAccessException exception) {
		if (exception.getMostSpecificCause() instanceof SQLException sql && sql.getMessage() != null
				&& ("23514".equals(sql.getSQLState()) || "23505".equals(sql.getSQLState()))) {
			String firstLine = sql.getMessage().lines().findFirst().orElse("");
			String message = firstLine.startsWith("ERROR: ") ? firstLine.substring(7) : firstLine;
			if (message.startsWith("519 ") && message.length() > 4 && message.length() <= 504) {
				return message.substring(4);
			}
		}
		return null;
	}
}
