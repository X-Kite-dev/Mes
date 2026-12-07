package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.component.PermissionService;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mdm.feign.RemoteCustomerPartService;
import com.kitex.mom.mes.dto.MesAssemblyReworkSwapCommand;
import com.kitex.mom.mes.dto.MesComponentAssemblyCommand;
import com.kitex.mom.mes.dto.MesTaskReportVO;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.entity.MesWarehouseFeedEntity;
import com.kitex.mom.mes.enums.ReportModeEnum;
import com.kitex.mom.mes.mapper.MesAssemblyReworkSwapMapper;
import com.kitex.mom.mes.mapper.MesAssemblySubassemblyMapper;
import com.kitex.mom.mes.mapper.MesComponentAssemblyMapper;
import com.kitex.mom.mes.mapper.MesRemovedComponentReceiptMapper;
import com.kitex.mom.mes.mapper.MesTaskArrangeMapper;
import com.kitex.mom.mes.mapper.MesTaskMapper;
import com.kitex.mom.mes.service.MesIdentifierBindingService;
import com.kitex.mom.mes.service.MesIdentifierMappingService;
import com.kitex.mom.mes.service.MesWarehouseFeedBirthService;
import com.kitex.mom.mes.service.MesWarehouseFeedService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/**
 * 组件扫码装配业务编排。只向库传已认证的组织、工人和原派工；
 * 槽位占用、幂等、原投料及报工一致性在正式事务中复核。
 */
@Service
@RequiredArgsConstructor
public class MesComponentAssemblyService {

	private static final int MAX_RECEIPT_SIZE = 256 * 1024;

	private static final Set<String> ACTIONS = Set.of("INSTALL", "REMOVE", "REPLACE", "HANDOVER");

	private final MesActualFactoryAccessService access;

	private final PermissionService permissions;

	private final MesExecutionTaskLock taskLock;

	private final MesTaskArrangeMapper arranges;

	private final MesTaskMapper tasks;

	private final MesComponentAssemblyMapper assembly;

	private final MesAssemblySubassemblyMapper subassembly;

	private final MesAssemblyReworkSwapMapper reworkSwap;
	private final MesRemovedComponentReceiptMapper removedComponentReceipts;

	private final MesPhysicalTransformSourceScopeLock sourceScope;

	private final MesWarehouseFeedService feeds;

	private final MesWarehouseFeedBirthService feedBirths;

	private final MesPhysicalTransformCodec codec;

	private final MesIdentifierBindingService bindings;

	private final MesIdentifierMappingService mappings;

	private final MesReportNodeGate nodeGate;

	private final RemoteCustomerPartService parts;

	/** 按原派工冻结配置、实际岗位及原账索引核入口，不读取装配明细和候选。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public MesComponentAssemblyCommand.Entry entry(String arrangeId) {
		var owner = owner("read");
		long id = codec.id(arrangeId);
		var arrange = readArrange(owner, id, false);
		boolean available = assembly.installed() && Boolean.TRUE.equals(assembly.ready());
		boolean recover = available && permissions.hasPermission("mesTaskReport:report", "mesStationPass:report");
		String history = available ? historyParent(owner, id) : null;
		boolean operate = recover && entryOperable(arrange, owner, id);
		return new MesComponentAssemblyCommand.Entry(Long.toString(owner.tenant()), owner.factory(),
				Long.toString(owner.actor()), Long.toString(id), operate, history != null, recover, history);
	}

	/** 普通装配核原冻结槽位，正式逐件返工核本派工实际批准件及已有换件能力。 */
	private boolean entryOperable(MesTaskArrangeEntity arrange, Owner owner, long id) {
		if (MesAssemblySlotEngineering.configured(arrange)) {
			return canWork(arrange, owner) && (inProduction(arrange) || subassemblyAvailable());
		}
		ReportModeEnum mode = ReportModeEnum.fromCodes(arrange.getReportMode(), arrange.getRouteType());
		return (mode == ReportModeEnum.ONE_CODE || mode == ReportModeEnum.PACKAGE_ONE_CODE)
				&& inProduction(arrange)
				&& assigned(arrange, owner) && writeAllowed(owner) && reworkSwap.installed()
				&& assembly.hasReworkOrigin(owner.tenant(), owner.factory(), id);
	}

	/** 各阶段的正式流水均以同一租户、工厂和派工索引核对。一个总成足以定位原单入口。 */
	private String historyParent(Owner owner, long id) {
		String parent = assembly.historyParent(owner.tenant(), owner.factory(), id);
		if (parent == null && Boolean.TRUE.equals(subassembly.installed())) {
			parent = assembly.handoverHistoryParent(owner.tenant(), owner.factory(), id);
		}
		if (parent == null && assembly.reworkInstalled()) {
			parent = assembly.reworkHistoryParent(owner.tenant(), owner.factory(), id);
		}
		if (parent == null && reworkSwap.installed()) {
			parent = assembly.swapHistoryParent(owner.tenant(), owner.factory(), id);
		}
		return parent;
	}

	/**
	 * 获取当前租户、工厂和原派工的装配页面数据。
	 * 普通派工取自己的冻结槽位。正式逐件返工取原判退件的实际在位组件。
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public ObjectNode workbench(String arrangeId, String parentSerial) {
		var owner = owner("read");
		long id = codec.id(arrangeId);
		var arrange = readArrange(owner, id, false);
		String parent = parentSerial == null ? null : codec.code(parentSerial, "总成规范码", 200);
		boolean configured = MesAssemblySlotEngineering.configured(arrange);
		ObjectNode result = JsonNodeFactory.instance.objectNode();
		boolean retaining = false;
		if (configured) {
			ready();
			result = document(assembly.state(owner.tenant(), owner.factory(), id, parent));
		}
		else {
			result.putArray("slots");
			String rework = readRework(owner, id, parent);
			if (rework != null) {
				ObjectNode view = document(rework);
				boolean mayWrite = assigned(arrange, owner) && permissions.hasPermission("mesTaskReport:report", "mesStationPass:report")
						&& writeAllowed(owner);
				view.put("canPrepareReplacement", mayWrite && view.path("supportsReplacement").asBoolean(false) && inProduction(arrange)
						&& !"EFFECTIVE".equals(view.path("latestReport").path("status").asText()));
				view.put("canCancelReplacement", mayWrite && view.path("replacements").isArray()
						&& (inProduction(arrange) || "PAUSE".equals(arrange.getStatus())));
				result.set("rework", view);
				retaining = true;
			}
		}
		result.put("enabled", configured || retaining || assembly.installed() && historyParent(owner, id) != null);
		result.put("genealogyEnabled", Boolean.TRUE.equals(assembly.genealogyInstalled()));
		boolean handover = configured && subassemblyAvailable();
		result.put("releasedWipEnabled", handover);
		boolean canWork = configured && canWork(arrange, owner);
		result.put("canOperate", canWork && inProduction(arrange));
		result.put("canHandover", canWork && handover);
		result.put("tenantId", Long.toString(owner.tenant()));
		result.put("factoryCode", owner.factory());
		result.put("actorUserId", Long.toString(owner.actor()));
		result.put("arrangeId", arrangeId);
		result.put("arrangeCode", arrange.getCode());
		result.put("worksiteCode", arrange.getActualWorksiteCode());
		result.put("parentSerial", parent);
		return result;
	}

	/** 在新件实扫后按原批准槽位及实际接收工位定位领用件。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public JsonNode reworkSwapCandidates(String rawArrange, String rawParent, String rawInstall, String rawSerial) {
		Owner owner = owner("write");
		require(reworkSwap.installed(), "请先安装 V4 第499节返工换件目录");
		long arrangeId = codec.id(rawArrange);
		requireSwapOperator(readArrange(owner, arrangeId, false), owner, false);
		String parent = codec.code(rawParent, "返工总成码", 200);
		String serial = codec.code(rawSerial, "新组件实扫码", 200);
		return array(reworkSwap.candidates(owner.tenant(), owner.factory(), arrangeId, parent, codec.id(rawInstall), serial));
	}

	/** 首次核对帧锁定真实派工。同一本人原号重投可在状态推进后读回结果。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public JsonNode prepareReworkSwap(MesAssemblyReworkSwapCommand command) {
		Owner owner = owner("write");
		require(command != null, "缺少返工换件核对内容");
		assertSwapOwner(owner, command.expectedTenantId(), command.expectedFactoryCode(), command.expectedActorUserId());
		String request = requestId(command.requestId());
		long arrangeId = codec.id(command.arrangeId());
		if (reworkSwap.receipt(owner.tenant(), owner.factory(), owner.actor(), request) == null) {
			var before = taskLock.arrange(arrangeId);
			var arrange = readArrange(owner, arrangeId, true);
			taskLock.assertArrange(before, arrange);
			requireSwapOperator(arrange, owner, false);
		}
		try {
			return document(reworkSwap.prepare(owner.tenant(), owner.factory(), owner.actor(), owner.account(),
					IdWorker.getId(), request, arrangeId, codec.code(command.parentSerial(), "返工总成码", 200),
					codec.id(command.previousInstallationId()), codec.code(command.oldSerial(), "旧件实扫码", 200),
					codec.id(command.newFeedId()), codec.code(command.newSerial(), "新件实扫码", 200),
					codec.code(command.isolationLabel(), "工位隔离标签", 100), codec.code(command.reason(), "换件原因", 500)));
		}
		catch (DataAccessException failure) {
			throw persistenceFailure(failure, false);
		}
	}

	/** 取消准备前核原派工是否仍由此人在实际工位负责。已过账由正式报工纠正办理。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public JsonNode cancelReworkSwap(MesAssemblyReworkSwapCommand.Cancel command) {
		Owner owner = owner("write");
		require(command != null, "缺少待取消的换件原号");
		assertSwapOwner(owner, command.expectedTenantId(), command.expectedFactoryCode(), command.expectedActorUserId());
		long arrangeId = codec.id(command.arrangeId());
		var before = taskLock.arrange(arrangeId);
		var arrange = readArrange(owner, arrangeId, true);
		taskLock.assertArrange(before, arrange);
		requireSwapOperator(arrange, owner, true);
		try {
			return document(reworkSwap.cancel(owner.tenant(), owner.factory(), owner.actor(), arrangeId,
					requestId(command.requestId()), codec.code(command.reason(), "取消原因", 500)));
		}
		catch (DataAccessException failure) {
			throw persistenceFailure(failure, false);
		}
	}

	/** 恢复当前本人在原工厂提交的换件。空回执仍按原号核对。 */
	@Transactional(readOnly = true)
	public JsonNode reworkSwapReceipt(String rawRequest) {
		Owner owner = owner("read");
		require(reworkSwap.installed(), "请先安装 V4 第499节返工换件目录");
		String raw = reworkSwap.receipt(owner.tenant(), owner.factory(), owner.actor(), requestId(rawRequest));
		return raw == null ? null : document(raw);
	}

	/** 同一码可返回多份候选，由作业员确认原批次和投料，提交时重新核验。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public JsonNode candidates(String arrangeId, String parentSerial, String slotCode, String componentSerial) {
		var owner = owner("write");
		long id = codec.id(arrangeId);
		var arrange = readArrange(owner, id, false);
		boolean handover = subassemblyAvailable();
		require(canPrepare(arrange, owner) && (handover || inProduction(arrange)),
				"请在已接收的原单件派工按工位准备组件，由当前指定员工办理");
		ready();
		String parent = codec.code(parentSerial, "总成规范码", 200);
		String slot = codec.code(slotCode, "冻结槽位", 64);
		String serial = codec.code(componentSerial, "组件序列号", 200);
		require(!parent.equals(serial), "组件序列号与总成相同，请核实际标签");
		ArrayNode candidates = JsonNodeFactory.instance.arrayNode();
		if (inProduction(arrange)) {
			String raw = assembly.candidates(owner.tenant(), owner.factory(), id, parent, slot, serial);
			require(raw != null, "当前槽位不能选择该组件，请核对原派工和部件");
			candidates.addAll(array(raw));
		}
		if (handover) {
			String raw = subassembly.candidates(owner.tenant(), owner.factory(), id, parent, slot, serial);
			require(raw != null, "原件交接范围与当前槽位不符");
			candidates.addAll(array(raw));
		}
		return candidates;
	}

	/**
	 * 先按本人原号恢复，再锁本次真实归属。没有已办回执时，重新核验派工、人员和扫描身份；
	 * 应答中断时提交原输入，由数据库按完整命令内容拒绝同号异文。
	 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public JsonNode execute(MesComponentAssemblyCommand command) {
		var owner = owner("write");
		Selection selection = selection(command, owner);
		ready();
		if (selection.handover() != null) {
			return executeHandover(owner, selection);
		}
		require(subassemblyOriginal(owner, selection.request()) == null,
				"这个原号已经用于子总成交接，请按原内容查回执");
		if (original(owner, selection.request()) != null) {
			return write(owner, selection, IdWorker.getId(), selection.feed());
		}

		var before = taskLock.arrange(selection.arrange());
		if (original(owner, selection.request()) != null) {
			return write(owner, selection, IdWorker.getId(), selection.feed());
		}
		var arrange = readArrange(owner, selection.arrange(), true);
		taskLock.assertArrange(before, arrange);
		requireOperable(arrange, owner);
		if (!"REMOVE".equals(selection.action())) {
			assertParent(owner, arrange, selection.parent(), true);
		}
		return write(owner, selection, IdWorker.getId(), selection.feed());
	}

	/**
	 * 交接按原号恢复，再独占同厂实物来源域。正式扣出、投料出生、安装及原号在本事务原子落账。
	 * 开工前仅办理实物交接形成现场投料，开工门仍按真实原投料核算齐套。
	 */
	private JsonNode executeHandover(Owner owner, Selection selection) {
		require(subassemblyAvailable(), "请先核对子总成交接数据库升级第497节");
		var source = selection.handover();
		if (source.releaseReceiptId() != null) {
			require(Boolean.TRUE.equals(subassembly.recoveredComponentInstalled())
							&& Boolean.TRUE.equals(subassembly.recoveredComponentReady()),
					"请先核对放行旧件交接的数据库升级第503节");
		}
		long operationId = IdWorker.getId();
		try {
			if (subassemblyOriginal(owner, selection.request()) != null) {
				var original = beginHandover(owner, selection, operationId);
				require(original.path("replayed").asBoolean(false) && original.path("receipt").isObject(),
						"交接原号状态待核，请从原回执恢复");
				return original.get("receipt");
			}
			require(original(owner, selection.request()) == null, "这个原号已用于其他装配操作，请查原回执");
			sourceScope.acquire(owner.tenant(), owner.factory());
			var origin = beginHandover(owner, selection, operationId);
			if (origin.path("replayed").asBoolean(false)) {
				require(origin.path("receipt").isObject(), "交接原号缺少完整回执");
				return origin.get("receipt");
			}
			boolean installNow = !"HANDOVER".equals(selection.action());
			var ownership = taskLock.arrange(selection.arrange());
			var arrange = readArrange(owner, selection.arrange(), true);
			taskLock.assertArrange(ownership, arrange);
			require(canPrepare(arrange, owner) && (!installNow || inProduction(arrange)),
					"操作人和实际工位须与已接收的目标派工一致，安装须先开工");
			assertParent(owner, arrange, selection.parent(), installNow);
			require(Long.toString(source.stockId()).equals(origin.path("sourceStockId").asText())
					&& Objects.equals(source.reportId(), evidenceId(origin, "sourceReportId"))
					&& Objects.equals(source.releaseReceiptId(), evidenceId(origin, "sourceReleaseReceiptId"))
					&& Long.toString(source.birthFlowId()).equals(origin.path("sourceBirthFlowId").asText())
					&& selection.serial().equals(origin.path("componentSerial").asText()),
					"实际交接来源与本次原扫码不一致");
			var slot = MesAssemblySlotEngineering.readFrozen(arrange).getSlots().stream()
					.filter(item -> selection.slot().equals(item.getSlotCode())).findFirst()
					.orElseThrow(() -> new CheckedException("交接槽位不在原派工冻结范围"));
			var feed = new MesWarehouseFeedEntity();
			feed.setTaskCode(arrange.getTaskCode());
			feed.setArrangeCode(arrange.getCode());
			feed.setProduceTaskCode(arrange.getProduceTaskCode());
			feed.setRequirementMatCode(slot.getMaterialCode());
			feed.setMatCode(codec.code(origin.path("materialCode").asText(), "交接物料", 100));
			feed.setMatBarcode(selection.serial());
			feed.setMatUnit(slot.getUnit());
			feed.setFeedNum(BigDecimal.ONE);
			var posted = source.releaseReceiptId() == null
					? feeds.saveAssemblySubassemblyFeed(feed, source.stockId(), source.reportId(), arrange.getActualWorksiteCode())
					: feeds.saveAssemblyRecoveredComponentFeed(feed, source.stockId(), source.releaseReceiptId(),
							arrange.getActualWorksiteCode());
			var birth = feedBirths.evidence(posted.getId());
			require("RECORDED".equals(birth.status()) && birth.sources().size() == 1
					&& Objects.equals(birth.sources().get(0).getStockId(), source.stockId()),
					"原件尚未形成唯一实际投料出库，交接回滚");
			if (installNow) {
				write(owner, selection, operationId, posted.getId());
			}
			return document(subassembly.finish(owner.tenant(), owner.factory(), owner.actor(), operationId,
					posted.getId(), birth.sources().get(0).getOutflowId()));
		}
		catch (DataAccessException failure) {
			throw persistenceFailure(failure, true);
		}
	}

	/** 空来源字段是业务类型的一部分，存在时按主键精确核对。 */
	private Long evidenceId(JsonNode origin, String field) {
		return origin.hasNonNull(field) ? codec.id(origin.path(field).textValue()) : null;
	}

	private ObjectNode beginHandover(Owner owner, Selection selection, long operationId) {
		var source = selection.handover();
		if (source.releaseReceiptId() != null) {
			return document(subassembly.beginRecoveredComponent(owner.tenant(), owner.factory(), owner.actor(), owner.account(),
					operationId, selection.request(), selection.arrange(), selection.parent(), selection.action(), selection.slot(),
					source.stockId(), source.releaseReceiptId(), source.birthFlowId(), selection.serial(), selection.previous(),
					selection.reason()));
		}
		return document(subassembly.begin(owner.tenant(), owner.factory(), owner.actor(), owner.account(), operationId,
				selection.request(), selection.arrange(), selection.parent(), selection.action(), selection.slot(),
				source.stockId(), source.reportId(), source.birthFlowId(), selection.serial(), selection.previous(),
				selection.reason()));
	}

	/** 仅以当前本人、租户和实际工厂查永久回执。 */
	@Transactional(readOnly = true)
	public JsonNode receipt(String requestId) {
		var owner = owner("read");
		ready();
		String id = requestId(requestId);
		String raw = subassemblyOriginal(owner, id);
		if (raw == null) {
			raw = original(owner, id);
		}
		return raw == null ? null : document(raw);
	}

	/** 读取总成到组件、组件到使用总成的分页履历。游标使用原账主键的十进制文本。 */
	@Transactional(readOnly = true)
	public ObjectNode trace(String rawSerial, String direction, String beforeId) {
		var owner = owner("read");
		ready();
		require("PARENT".equals(direction) || "COMPONENT".equals(direction), "装配追溯方向无效");
		String serial = codec.code(rawSerial, "追溯规范码", 200);
		Long before = beforeId == null ? null : codec.id(beforeId);
		String result = assembly.reworkInstalled()
				? assembly.traceWithRework(owner.tenant(), owner.factory(), serial, direction, before)
				: assembly.trace(owner.tenant(), owner.factory(), serial, direction, before);
		return document(result);
	}

	/**
	 * 浏览当前一层或精确到原报工的一层装配关系。租户及工厂来自实授权限，子件沿实际来源报工下查。
	 * 由前序原安装反查时沿该安装精确核对上级，分页使用原安装主键。
	 */
	@Transactional(readOnly = true)
	public ObjectNode genealogy(String rawSerial, String direction, String reportId, String beforeId,
			String viaInstallationId) {
		var owner = owner("read");
		requireGenealogy();
		require("PARENT".equals(direction) || "COMPONENT".equals(direction), "装配追溯方向无效");
		String serial = codec.code(rawSerial, "追溯规范码", 200);
		Long report = reportId == null ? null : codec.id(reportId);
		Long before = beforeId == null ? null : codec.id(beforeId);
		Long viaInstallation = viaInstallationId == null ? null : codec.id(viaInstallationId);
		try {
			return document(assembly.genealogy(owner.tenant(), owner.factory(), serial, direction, report, before,
					viaInstallation));
		}
		catch (DataAccessException failure) {
			throw genealogyFailure(failure, "所选原报工或安装与当前工厂和实物码不符，请重新核对");
		}
	}

	/** 从实际安装原号核对结束动作、异岗退回及逐笔报工，分页游标与原安装独立绑定。 */
	@Transactional(readOnly = true)
	public ObjectNode genealogyEvidence(String installationId, String beforeReportId) {
		var owner = owner("read");
		requireGenealogy();
		long installation = codec.id(installationId);
		Long before = beforeReportId == null ? null : codec.id(beforeReportId);
		try {
			return document(assembly.genealogyEvidence(owner.tenant(), owner.factory(), installation, before));
		}
		catch (DataAccessException failure) {
			throw genealogyFailure(failure, "当前实际工厂未找到该安装原单");
		}
	}

	/** 目录未升级或保护不完整时给出明确的实施提示。 */
	private void requireGenealogy() {
		require(Boolean.TRUE.equals(assembly.genealogyInstalled()) && Boolean.TRUE.equals(assembly.genealogyReady()),
				"请先核对多级装配追溯数据库升级第504节");
	}

	/** 仅将数据库已明确识别的原号归属问题转换为业务提示。 */
	private RuntimeException genealogyFailure(DataAccessException failure, String businessMessage) {
		if (failure.getMostSpecificCause() instanceof SQLException sql && "P4960".equals(sql.getSQLState())) {
			return new CheckedException(businessMessage);
		}
		return failure;
	}

	/** 读取原工单后复用现有规范码解析及前序节点门，原总成扫码不创建虚拟产出。 */
	private void assertParent(Owner owner, MesTaskArrangeEntity arrange, String parent, boolean installNow) {
		var candidates = tasks.selectList(new LambdaQueryWrapper<MesTaskEntity>()
				.eq(MesTaskEntity::getTenantId, owner.tenant())
				.eq(MesTaskEntity::getFactoryCode, owner.factory())
				.eq(MesTaskEntity::getCode, arrange.getTaskCode()).last("LIMIT 2"));
		require(candidates.size() == 1 && !"REWORK".equals(candidates.get(0).getResourceType()),
				"装配须来自正常生产的唯一实际工单");
		var task = candidates.get(0);
		bindings.assertOrdinaryScanAllowed(parent);
		var report = new MesTaskReportVO();
		report.setTransferCode(parent);
		mappings.resolve(arrange, task, ReportModeEnum.ONE_CODE, report);
		require(Objects.equals(parent, report.getTransferCode()), "请扫描总成规范码后再办理装配");
		var response = parts.getPartCodeByMatCode(arrange.getMatCode());
		require(response != null && response.isOk() && response.getData() != null,
				"总成物料的条码规则暂不可核对");
		try {
			require(response.getData().stream()
					.filter(row -> Objects.equals(row.getTenantId(), owner.tenant()))
					.filter(row -> Objects.equals(row.getFactoryCode(), owner.factory()))
					.anyMatch(row -> row.getRegular() != null && !row.getRegular().isBlank()
							&& Pattern.matches(row.getRegular(), parent)), "总成条码与当前派工生产物料不符");
		}
		catch (PatternSyntaxException invalid) {
			throw new CheckedException("总成物料条码规则无效，请核对主数据", invalid);
		}
		if (installNow) {
			nodeGate.validate(arrange, ReportModeEnum.ONE_CODE, parent, false, BigDecimal.ONE);
		}
	}

	/** 严格读取命令正文，装卸不接受缺失的实物或上一安装回执。 */
	private Selection selection(MesComponentAssemblyCommand command, Owner owner) {
		require(command != null, "缺少装配命令");
		require(Long.toString(owner.tenant()).equals(command.expectedTenantId())
				&& owner.factory().equals(command.expectedFactoryCode())
				&& Long.toString(owner.actor()).equals(command.expectedActorUserId()),
				"装配命令的原工厂或操作人员已变化，请重新扫码");
		String action = command.action();
		require(action != null && ACTIONS.contains(action), "请选择安装、拆下、更换或交接");
		boolean needsNew = !"REMOVE".equals(action);
		boolean needsPrevious = "REPLACE".equals(action) || "REMOVE".equals(action);
		boolean recovered = "RECOVERED_COMPONENT".equals(command.sourceKind());
		boolean direct = recovered || "SUBASSEMBLY".equals(command.sourceKind());
		require((needsNew && !direct) == (command.sourceFeedId() != null)
				&& needsNew == (command.componentSerial() != null)
				&& needsPrevious == (command.expectedInstallId() != null), "组件来源或原装配回执不完整");
		require(!"HANDOVER".equals(action) || direct, "交接须使用尚未投料的同厂正式放行原件");
		HandoverSource source = handoverSource(command, direct, needsNew, recovered);
		String parent = codec.code(command.parentSerial(), "总成规范码", 200);
		String serial = needsNew ? codec.code(command.componentSerial(), "组件序列号", 200) : null;
		require(!parent.equals(serial), "组件序列号与总成相同，请核实际标签");
		String reason = command.reason() == null ? null : command.reason().strip();
		require((reason == null || reason.length() <= 500)
				&& (!needsPrevious || reason != null && !reason.isEmpty()), "拆下、更换须记录500字以内的实际原因");
		return new Selection(requestId(command.requestId()), codec.id(command.arrangeId()), parent, action,
				codec.code(command.slotCode(), "冻结槽位", 64),
				needsNew && !direct ? codec.id(command.sourceFeedId()) : null, serial,
				needsPrevious ? codec.id(command.expectedInstallId()) : null,
				reason == null || reason.isEmpty() ? null : reason, source);
	}

	/** 来源凭证与命令类型一一对应，旧件必须提交原库存的独立质量回执。 */
	private HandoverSource handoverSource(MesComponentAssemblyCommand command, boolean direct, boolean needsNew,
			boolean recovered) {
		if (!direct) {
			require(command.sourceKind() == null && command.sourceStockId() == null && command.sourceReportId() == null
					&& command.sourceReleaseReceiptId() == null && command.sourceBirthFlowId() == null
					&& command.handoverConfirmed() == null, "已投组件不能同时提交库存交接依据");
			return null;
		}
		require(needsNew && Boolean.TRUE.equals(command.handoverConfirmed()), "请确认实际收到所扫原件");
		require(recovered ? command.sourceReportId() == null : command.sourceReleaseReceiptId() == null,
				"原报工与独立质量放行回执须与本次交接来源相符");
		return new HandoverSource(codec.id(command.sourceStockId()),
				recovered ? null : codec.id(command.sourceReportId()),
				recovered ? codec.id(command.sourceReleaseReceiptId()) : null, codec.id(command.sourceBirthFlowId()));
	}

	private JsonNode write(Owner owner, Selection selection, long operationId, Long feedId) {
		try {
			return document(assembly.execute(owner.tenant(), owner.factory(), owner.actor(), owner.account(),
					operationId, selection.request(), selection.arrange(), selection.parent(), selection.action(),
					selection.slot(), feedId, selection.serial(), selection.previous(), selection.reason()));
		}
		catch (DataAccessException failure) {
			throw persistenceFailure(failure, false);
		}
	}

	private RuntimeException persistenceFailure(DataAccessException failure, boolean handover) {
		if (failure.getMostSpecificCause() instanceof SQLException sql) {
			if ("P4990".equals(sql.getSQLState())) {
				return new CheckedException("换件未入账。请核对批准用量、在位旧件、新件投料及原回执");
			}
			if ("P4960".equals(sql.getSQLState())) {
				return new CheckedException(handover
						? "本次交接未入账。请核对半成品放行、指定父件、槽位和原回执"
						: "本次装配未入账。请核对槽位当前组件、投料余额和原回执");
			}
			if ("55P03".equals(sql.getSQLState())) {
				return new CheckedException("原派工或组件正在处理，请保留原号核对回执");
			}
		}
		return failure;
	}

	private String original(Owner owner, String request) {
		return assembly.receipt(owner.tenant(), owner.factory(), owner.actor(), request);
	}

	private String subassemblyOriginal(Owner owner, String request) {
		return Boolean.TRUE.equals(subassembly.installed())
				? subassembly.receipt(owner.tenant(), owner.factory(), owner.actor(), request) : null;
	}

	private boolean subassemblyAvailable() {
		return Boolean.TRUE.equals(subassembly.installed()) && Boolean.TRUE.equals(subassembly.ready());
	}

	private void ready() {
		require(Boolean.TRUE.equals(assembly.ready()), "请先安装组件装配数据库升级第496节");
	}

	private String requestId(String raw) {
		String value = codec.code(raw, "装配原号", 36);
		try {
			require(UUID.fromString(value).toString().equals(value), "装配原号必须是标准UUID文本");
		}
		catch (IllegalArgumentException failure) {
			throw new CheckedException("装配原号必须是标准UUID文本");
		}
		return value;
	}

	private MesTaskArrangeEntity readArrange(Owner owner, long id, boolean lock) {
		var query = new LambdaQueryWrapper<MesTaskArrangeEntity>()
				.eq(MesTaskArrangeEntity::getTenantId, owner.tenant())
				.eq(MesTaskArrangeEntity::getFactoryCode, owner.factory())
				.eq(MesTaskArrangeEntity::getId, id);
		if (lock) {
			query.last("FOR UPDATE NOWAIT");
		}
		var arrange = arranges.selectOne(query);
		require(arrange != null, "当前实际工厂没有该派工");
		return arrange;
	}

	private boolean assigned(MesTaskArrangeEntity arrange, Owner owner) {
		return arrange.getActualWorksiteCode() != null && !arrange.getActualWorksiteCode().isBlank()
				&& arrange.getWorkerCode() != null && Arrays.stream(arrange.getWorkerCode().split(","))
				.map(String::strip).anyMatch(owner.account()::equals);
	}

	private boolean inProduction(MesTaskArrangeEntity arrange) {
		return "PRODUCT".equals(arrange.getStatus()) && arrange.getStartTime() != null;
	}

	private boolean canPrepare(MesTaskArrangeEntity arrange, Owner owner) {
		return (inProduction(arrange) || "RECEIVE".equals(arrange.getStatus()) && arrange.getStartTime() == null)
				&& assigned(arrange, owner) && MesAssemblySlotEngineering.configured(arrange)
				&& ReportModeEnum.fromCodes(arrange.getReportMode(), arrange.getRouteType()) == ReportModeEnum.ONE_CODE;
	}

	/** 只读人员可继续查账；写按钮同时使用真实角色与工厂写权。 */
	private boolean canWork(MesTaskArrangeEntity arrange, Owner owner) {
		if (!canPrepare(arrange, owner)
				|| !permissions.hasPermission("mesTaskReport:report", "mesStationPass:report")) {
			return false;
		}
		return writeAllowed(owner);
	}

	private boolean writeAllowed(Owner owner) {
		try {
			return owner.factory().equals(access.require("write"));
		}
		catch (CheckedException rejected) {
			return false;
		}
	}

	/** 按现场目录读取返工工作台，收件之前的版本仍能查询原换件。 */
	private String readRework(Owner owner, long id, String parent) {
		if (removedComponentReceipts.qualityInstalled()) {
			return removedComponentReceipts.qualityWorkbench(owner.tenant(), owner.factory(), id, parent);
		}
		if (removedComponentReceipts.installed()) {
			return removedComponentReceipts.workbench(owner.tenant(), owner.factory(), id, parent);
		}
		if (reworkSwap.installed()) {
			return reworkSwap.workbench(owner.tenant(), owner.factory(), id, parent);
		}
		return assembly.reworkInstalled() ? assembly.reworkWorkbench(owner.tenant(), owner.factory(), id, parent) : null;
	}

	private void assertSwapOwner(Owner owner, String tenant, String factory, String actor) {
		require(reworkSwap.installed(), "请先安装 V4 第499节返工换件目录");
		require(Long.toString(owner.tenant()).equals(tenant) && owner.factory().equals(factory)
				&& Long.toString(owner.actor()).equals(actor), "原扫码准备的租户、工厂或作业员已变化");
	}

	private void requireSwapOperator(MesTaskArrangeEntity arrange, Owner owner, boolean cancelling) {
		ReportModeEnum mode = ReportModeEnum.fromCodes(arrange.getReportMode(), arrange.getRouteType());
		require(assigned(arrange, owner) && (inProduction(arrange) || cancelling && "PAUSE".equals(arrange.getStatus()))
				&& (mode == ReportModeEnum.ONE_CODE || mode == ReportModeEnum.PACKAGE_ONE_CODE),
				"请由实际工位的指定逐件返工作业员办理本单换件");
	}

	private void requireOperable(MesTaskArrangeEntity arrange, Owner owner) {
		require(inProduction(arrange) && canPrepare(arrange, owner),
				"请由当前已开工单件派工的指定员工在实际工位办理装配");
	}

	private ObjectNode document(String raw) {
		require(raw != null, "没有取得组件装配原件，请核对当前派工和槽位");
		return (ObjectNode) codec.objectDocument(raw, MAX_RECEIPT_SIZE);
	}

	private ArrayNode array(String raw) {
		// 使用共用严格JSON读取器核大小、结构及重复字段，数组内容不改变原数据库值。
		var values = document("{\"rows\":" + raw + "}").path("rows");
		require(values instanceof ArrayNode, "组件候选回执格式异常");
		return (ArrayNode) values;
	}

	private Owner owner(String permission) {
		String factory = access.require(permission);
		var user = SecurityUtils.getUser();
		return new Owner(TenantContextHolder.getTenantId(), factory, user.getId(), user.getUsername());
	}

	private record Owner(long tenant, String factory, long actor, String account) {
	}

	private record Selection(String request, long arrange, String parent, String action, String slot, Long feed,
			String serial, Long previous, String reason, HandoverSource handover) {
	}

	/** 精确交接的库存出生及来源凭证，原末序报工与独立放行回执互斥。 */
	private record HandoverSource(long stockId, Long reportId, Long releaseReceiptId, long birthFlowId) {
	}
}
