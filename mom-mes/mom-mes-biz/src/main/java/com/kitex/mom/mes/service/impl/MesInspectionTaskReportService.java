package com.kitex.mom.mes.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.dto.MesDispatchReportOutputDTO.InspectionReport;
import com.kitex.mom.mes.dto.MesReportInboundLedger;
import com.kitex.mom.mes.dto.MesReworkPieceSource;
import com.kitex.mom.qms.entity.QmsInspectionProcedureTaskEntity;
import com.kitex.mom.mes.dto.MesReportSourceAssignmentDTO;
import com.kitex.mom.mes.entity.MesInspectionGenRecordEntity;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.mapper.MesDispatchHistoryMapper;
import com.kitex.mom.mes.service.MesReportSourceAssignmentService;
import com.kitex.mom.qms.api.feign.RemoteProcedureService;
import com.kitex.mom.qms.dto.inspection.InspectionProcedureSourceContract;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;

/** 从原工序检验任务核实生产报工，供质检员按单件过站、来源计划及原入库申请追溯。 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class MesInspectionTaskReportService {

	private static final ObjectMapper JSON = new ObjectMapper();
	private final MesActualFactoryAccessService access;
	private final RemoteProcedureService qms;
	private final MesDispatchHistoryMapper reports;
	private final MesQualityGateSourceEvidence evidence;
	private final MesReportInboundLedgerReader inbound;
	private final MesReportSourceAssignmentService assignments;

	/**
	 * @param tenantId 实际租户主键文本
	 * @param factoryCode 已核读权限的当前工厂
	 * @param inspectionId 入口 QMS 工序检验任务主键文本
	 * @param taskCode MES 送检工单号
	 * @param operationCode 实际工序任务号
	 * @param sourceRequestId 两域共同确认的报检创建号
	 * @param reports 本页具有原报检凭证的生产报工及其单位和质量余额
	 * @param unverified 本页引用了任务号但缺少匹配凭证的笔数
	 * @param nextAfter 下页游标，末页为空
	 * @param piece 单件查询已核实的过站凭证，普通列表为空
	 */
	@Schema(description = "工序检验任务关联的 MES 原报工")
	public record Page(String tenantId, String factoryCode, String inspectionId, String taskCode, String operationCode,
			String sourceRequestId, List<InspectionReport> reports, int unverified, String nextAfter, Piece piece) {
	}

	/**
	 * @param scannedIdentifier 本次输入的完整规范码或报工当时的原始扫码
	 * @param canonicalIdentifier 原报工与过站共同记录的规范单件码
	 * @param reportId 唯一有效原报工主键文本
	 * @param passId 引用该报工且数量为一的成功过站记录主键文本
	 */
	@Schema(description = "原检验任务中已核实的单件及过站")
	public record Piece(String scannedIdentifier, String canonicalIdentifier, String reportId, String passId) {
	}

	/** 分页读取同次报检的所有候选。游标按报工主键推进，跨派工也逐笔核实原件。 */
	public Page reports(long inspectionId, long after) {
		require(after >= 0, "报工分页起点无效");
		var record = original(inspectionId);
		var origin = link(record);
		var candidates = reports.inspectionTaskCandidates(record, "(^|[^0-9])" + inspectionId + "([^0-9]|$)",
				after, MesReportQualityLinks.PAGE_SIZE + 1, origin.lateLast(reports));
		var batch = MesReportQualityLinks.page(candidates, origin);
		return new Page(record.getTenantId().toString(), record.getFactoryCode(), Long.toString(inspectionId),
				record.getTaskCode(), record.getProduceTaskCode(), record.getSourceRequestId(), batch.rows(),
				batch.unverified(), batch.nextAfter(), null);
	}

	/** 按所扫单件码查整张检验任务。只接受同次原报检、唯一有效单件报工及对应的一次成功过站。 */
	public Page byPiece(long inspectionId, String identifier) {
		var record = original(inspectionId);
		var match = findPiece(record, identifier);
		var report = match.report();
		return new Page(record.getTenantId().toString(), record.getFactoryCode(), Long.toString(inspectionId),
				record.getTaskCode(), record.getProduceTaskCode(), record.getSourceRequestId(),
				List.of(MesReportQualityLinks.row(report, report.getShiftCode(), report.getShiftName())), 0, null, match.piece());
	}

	/** 原报工及同一快照中验证的单件身份，供查询和后续计划下钻复用。 */
	private record PieceMatch(MesDispatchHistoryMapper.InspectionCandidate report, Piece piece) {
	}

	private PieceMatch findPiece(MesInspectionGenRecordEntity record, String identifier) {
		require(identifier != null && !identifier.isBlank() && identifier.length() <= 200
				&& identifier.indexOf(0) < 0, "请输入有效的单件码，最多 200 个字符");
		var candidates = reports.inspectionPieceReports(record, "(^|[^0-9])" + record.getInspectionId() + "([^0-9]|$)", identifier);
		require(!candidates.isEmpty(), "本次报检未找到该单件码的逐件报工，请核对实物标签");
		var report = candidates.get(0);
		require(link(record).covers(report), "该码对应的原报工未能核实为本次报检");
		require(!"REVERSED".equals(report.getStatus()), "该件在本次报检的原报工已冲销");
		if (candidates.size() > 1) {
			require(Boolean.TRUE.equals(report.getCanonicalMatchOnly()), "原扫码对应多笔报工，请核对实物后使用规范单件码");
			require("REVERSED".equals(candidates.get(1).getStatus()), "本次报检有多笔未冲销的同码报工，请核对原件");
		}
		require("EFFECTIVE".equals(report.getStatus()) && isOne(report.getReportNum())
				&& isOne(MesReportOutputBalance.read(report).effective()), "该件报工当前有效数量未核实为一件");
		require(report.getTransferCode() != null && !report.getTransferCode().isBlank()
				&& report.getRequestId() != null && !report.getRequestId().isBlank()
				&& report.getArrangeCode() != null && !report.getArrangeCode().isBlank(), "原报工缺少单件码、派工或请求号");
		var passes = reports.inspectionPiecePasses(record, report.getId());
		require(passes.size() == 1, "本件缺少唯一原过站记录，请核对派工履历");
		var pass = passes.get(0);
		require(pass.getId() != null && pass.getId() > 0 && "PASSED".equals(pass.getResult()) && isOne(pass.getPassQuantity())
				&& Objects.equals(pass.getRequestId(), report.getRequestId())
				&& Objects.equals(pass.getTransferCode(), report.getTransferCode())
				&& Objects.equals(pass.getReportMode(), report.getReportMode())
				&& Objects.equals(pass.getArrangeCode(), report.getArrangeCode())
				&& Objects.equals(pass.getTaskCode(), report.getTaskCode())
				&& Objects.equals(pass.getProduceTaskCode(), report.getProduceTaskCode())
				&& (pass.getExecutionKind() == null || pass.getExecutionKind().isEmpty()
						|| "NORMAL".equals(pass.getExecutionKind())), "原过站与本件报工不一致");
		if (!identifier.equals(report.getTransferCode())) {
			checkOriginalScan(report, pass.getValidationSnapshot(), identifier);
		}

		var piece = new Piece(identifier, report.getTransferCode(), report.getId().toString(), pass.getId().toString());
		return new PieceMatch(report, piece);
	}

	private static boolean isOne(BigDecimal quantity) {
		return quantity != null && BigDecimal.ONE.compareTo(quantity) == 0;
	}

	/** 核原报工使用的解析快照。动态换码还须与当次过站保存的节点动作原文一致。 */
	private static void checkOriginalScan(MesTaskReportEntity report, String passSnapshot, String identifier) {
		boolean dynamic = report.getIdentifierBindingSnapshot() != null;
		String raw = dynamic ? report.getIdentifierBindingSnapshot() : report.getIdentifierResolutionSnapshot();
		require(raw != null && (!dynamic || passSnapshot != null), "原扫码缺少当次换码凭证，请使用规范单件码");
		try {
			JsonNode resolution = JSON.readTree(raw);
			require(resolution != null && identifier.equals(resolution.path("submittedIdentifier").textValue())
					&& report.getTransferCode().equals(resolution.path("canonicalIdentifier").textValue()),
					"当次换码凭证与实物码不一致，请核对规范单件码");
			String version = resolution.path("version").asText();
			if (dynamic) {
				JsonNode station = JSON.readTree(passSnapshot);
				require(("MES_NODE_BINDING_V1".equals(version) || "MES_NODE_BINDING_NODE_V2".equals(version))
						&& station != null && raw.equals(station.path("identifierBindingSnapshot").textValue()),
						"原过站未确认本次外码绑定，请核对规范单件码");
			} else {
				require("MES_IDENTIFIER_RESOLUTION_V1".equals(version) || "MES_REWORK_IDENTIFIER_RESOLUTION_V1".equals(version),
						"无法核实原扫码的解析版本，请核对规范单件码");
			}
		} catch (JsonProcessingException invalid) {
			throw new CheckedException("原扫码解析凭证损坏，请核对规范单件码", invalid);
		}
	}

	/** 每次入库翻页均复核所选报工属于入口检验任务，然后按原报工读申请和红冲余额。 */
	public MesReportInboundLedger inbound(long inspectionId, long reportId, int page) {
		require(reportId > 0 && page > 0, "原报工或入库页码无效");
		var record = original(inspectionId);
		verifiedReport(record, reportId);
		return inbound.read(reportId, page);
	}

	/**
	 * @param allocationId 冻结的 APS 来源行主键文本，直接计划工单可空
	 * @param issueNo 生产计划下发单号
	 * @param quantity 本笔归属量，以报工基本单位计的十进制文本
	 */
	@Schema(description = "单笔生产报工的计划归属份额")
	public record PlanShare(String allocationId, String issueNo, String quantity) {
	}

	/**
	 * @param tenantId 实际租户主键文本
	 * @param factoryCode 有查看权限的当前工厂
	 * @param inspectionId QMS 原工序检验任务主键文本
	 * @param sourceRequestId 两域共同确认的原报检请求号
	 * @param taskCode 原生产工单编码
	 * @param operationCode 送检的工序任务编码
	 * @param reportId 所选原报工主键文本
	 * @param unit 原报工基本单位，历史报工可能缺失
	 * @param state DIRECT 唯一来源、ASSIGNED 已核定、UNASSIGNED 待核定、STALE 待重核、
	 *              REVERSED 已冲销、NOT_APPLICABLE 未形成计划归属
	 * @param reason 本笔不能列示当前份额的原因
	 * @param assignmentId 当前有效显式核定版本的主键文本，直接归属或待核时为空
	 * @param shares 本笔仍有效的计划份额，无依据时为空列表
	 * @param piece 从扫码结果进入时重新核对的实物与过站，普通报工入口为空
	 */
	@Schema(description = "工序检验任务所选原报工的当前计划来源")
	public record PlanSources(String tenantId, String factoryCode, String inspectionId, String sourceRequestId,
			String taskCode, String operationCode, String reportId, String unit, String state, String reason,
			String assignmentId, List<PlanShare> shares, Piece piece) {
	}

	/**
	 * 先核本笔报工对原检验任务的引用，再用来源核定服务检查当前有效版本。仅返回所选报工份额。
	 * 核定结果属于报工；送检批内的部分返工还需另有实物或处置凭证。
	 */
	public PlanSources planSources(long inspectionId, long reportId) {
		return planSources(inspectionId, reportId, null, null);
	}

	/** 从扫码进入时重新核实原码、报工和过站三者；从普通列表进入仍按整笔有效份额查询。 */
	public PlanSources planSources(long inspectionId, long reportId, String identifier, Long passId) {
		require(reportId > 0, "请选择有效的原报工");
		var record = original(inspectionId);
		require((identifier == null) == (passId == null), "单件查询须同时提供原扫码和过站记录");
		var match = identifier == null ? null : findPiece(record, identifier);
		if (match != null) {
			require(match.report().getId() == reportId && match.piece().passId().equals(passId.toString()),
					"单件对应的报工或过站记录已变化，请重新扫码核对");
		}
		var report = match == null ? verifiedReport(record, reportId) : match.report();
		return planSources(record, report, match);
	}

	/** 已核实的报工与实物使用同一数据库快照计算计划归属，供岗位查询和正式取证共用。 */
	private PlanSources planSources(MesInspectionGenRecordEntity record, MesTaskReportEntity report, PieceMatch match) {
		var view = assignments.preview(report.getId());
		require(Objects.equals(view.getTenantId(), record.getTenantId().toString())
				&& Objects.equals(view.getFactoryCode(), record.getFactoryCode())
				&& Objects.equals(view.getTaskCode(), record.getTaskCode())
				&& Objects.equals(view.getTargetReportId(), report.getId().toString()), "来源核定与所选报工归属不符");
		var target = view.getReports().stream().filter(row -> view.getTargetReportId().equals(row.getReportId()))
				.findFirst().orElse(null);
		String state;
		String reason = null;
		String version = null;
		List<PlanShare> shares = List.of();
		if ("REVERSED".equals(report.getStatus())) {
			state = "REVERSED";
			reason = "原报工已冲销";
		} else if (!view.getGaps().isEmpty()) {
			state = "STALE";
			reason = view.getGaps().get(0);
		} else if (target == null) {
			state = "NOT_APPLICABLE";
			reason = "本笔报工未形成末序产出";
		} else if ("ASSIGNED".equals(target.getAssignmentState())) {
			state = "ASSIGNED";
			version = target.getAssignmentId();
			var issueNumbers = new HashMap<String, String>();
			view.getSources().forEach(row -> issueNumbers.put(row.getAllocationId(), row.getIssueNo()));
			shares = target.getAllocations().stream()
					.map(row -> new PlanShare(row.getAllocationId(), issueNumbers.get(row.getAllocationId()),
							row.getQuantity())).toList();
		} else if ("DIRECT".equals(target.getAssignmentState())) {
			String issue = directPlan(record, view);
			if (issue == null || issue.isBlank()) {
				state = "NOT_APPLICABLE";
				reason = "本工单未关联来源计划";
			} else {
				state = "DIRECT";
				String allocationId = view.getSources().isEmpty() ? null : view.getSources().get(0).getAllocationId();
				shares = List.of(new PlanShare(allocationId, issue, target.getEffectiveQuantity()));
			}
		} else {
			state = "UNASSIGNED".equals(target.getAssignmentState()) ? "UNASSIGNED" : "STALE";
			reason = target.getAssignmentReason();
			if (reason == null) {
				reason = "UNASSIGNED".equals(state) ? "末序报工尚未核定来源" : "本笔报工的来源需要重新核对";
			}
		}
		if (match != null && !shares.isEmpty() && (shares.size() != 1 || !isOne(new BigDecimal(shares.get(0).quantity())))) {
			// 历史合计即使等于 1，多个小数份额也不能指认这件实物属于哪张计划。
			state = "STALE";
			reason = "本件原报工未整件归属唯一计划，请核对来源核定";
			version = null;
			shares = List.of();
		}
		return new PlanSources(view.getTenantId(), record.getFactoryCode(), record.getInspectionId().toString(),
				record.getSourceRequestId(), record.getTaskCode(), record.getProduceTaskCode(), view.getTargetReportId(),
				report.getReportUnit(), state, reason, version, shares, match == null ? null : match.piece());
	}

	/** 独占 APS 来源用冻结分配行；旧式直接下达须回读同一工单的实际计划号。 */
	private String directPlan(MesInspectionGenRecordEntity record, MesReportSourceAssignmentDTO.Preview view) {
		if (view.getSources().size() == 1) {
			return view.getSources().get(0).getIssueNo();
		}
		var tasks = reports.tasks(record.getTenantId(), record.getFactoryCode(), record.getTaskCode());
		require(view.getSources().isEmpty() && tasks.size() == 1
				&& tasks.get(0).getId().toString().equals(view.getTaskId()), "报工未唯一归属原工单");
		return tasks.get(0).getPlanNo();
	}

	/** 入库和 PLAN 下钻须使用与原报检分页相同的关系核验。 */
	private MesTaskReportEntity verifiedReport(MesInspectionGenRecordEntity record, long reportId) {
		var report = reports.inspectionTaskReport(record, reportId);
		require(report != null, "当前工序未找到这笔报工");
		var origin = link(record);
		if (!origin.covers(report)) {
			var late = origin.lateLast(reports);
			require(late != null && reports.inspectionTaskLateLastReport(record, reportId, late),
					"该报工未引用本次原报检");
		}
		return report;
	}

	/** 先核真实工厂授权和 QMS 现存任务，再核 MES 唯一生成记录、原出站命令及 QMS 创建指纹。 */
	private MesInspectionGenRecordEntity original(long inspectionId) {
		require(inspectionId > 0, "请选择有效的工序检验任务");
		String factory = access.require("read");
		Long tenant = TenantContextHolder.getTenantId();
		var reply = qms.getTaskByIds(List.of(inspectionId));
		require(reply != null && reply.isOk() && reply.getData() != null, "QMS 工序检验任务暂时无法读取");
		require(reply.getData().size() == 1, "当前组织未找到该工序检验任务");
		return verifiedOrigin(inspectionId, tenant, factory, reply.getData().get(0));
	}

	/** 无论由岗位入口读取还是由 QMS 提供，均须与 MES 的原始报检及其回执逐项比对。 */
	private MesInspectionGenRecordEntity verifiedOrigin(long inspectionId, Long tenant, String factory,
			QmsInspectionProcedureTaskEntity task) {
		require(task != null && Objects.equals(task.getId(), inspectionId) && tenant.equals(task.getTenantId())
				&& factory.equals(task.getFactoryCode()) && "0".equals(task.getDelFlag()), "当前组织未找到该工序检验任务");
		require(task.getSourceRequestId() != null && task.getSourceRequestId().startsWith(InspectionProcedureSourceContract.REQUEST_PREFIX),
				"该任务未登记 MES 原报检，无法回查生产报工");
		var matches = reports.inspectionOrigins(tenant, factory, inspectionId);
		require(matches.size() == 1, "MES 原报检缺失或不唯一，请核对送检记录");
		var record = matches.get(0);
		try {
			evidence.verifyOriginal(record, task);
		} catch (MesQualityGateSourceEvidence.Rejected invalid) {
			throw new CheckedException(invalid.getMessage(), invalid);
		}
		return record;
	}

	/** 在同一事务内按 QMS 原样本核实单件及其唯一计划，核定变化、冲销或失去唯一性时拒绝取证。 */
	public MesReworkPieceSource.Proof reworkPieceSource(MesReworkPieceSource.Query query) {
		String factory = access.require("read");
		Long tenant = TenantContextHolder.getTenantId();
		require(query != null && query.inspectionId() != null && query.inspectionId() > 0
				&& tenant != null && tenant.equals(query.tenantId()) && factory.equals(query.factoryCode()),
				"质检样本不属于当前租户工厂");
		var task = new QmsInspectionProcedureTaskEntity();
		task.setId(query.inspectionId());
		task.setTenantId(tenant);
		task.setFactoryCode(factory);
		task.setDelFlag(query.delFlag());
		task.setSourceRequestId(query.requestId());
		task.setSourceRequestFingerprint(query.requestFingerprint());
		task.setOrderNo(query.taskCode());
		task.setSourceTaskCode(query.operationCode());
		task.setLabelType(query.phase());
		task.setMatCode(query.materialCode());
		task.setProcessCode(query.processCode());
		task.setStandardId(query.standardId());
		task.setBatchNo(query.batchNo());
		task.setOrderId(query.orderId());
		task.setNum(query.quantity());
		var record = verifiedOrigin(query.inspectionId(), tenant, factory, task);
		var match = findPiece(record, query.identifier());
		var plan = planSources(record, match.report(), match);
		require(plan.shares().size() == 1 && ("DIRECT".equals(plan.state()) || "ASSIGNED".equals(plan.state())),
				plan.reason() == null ? "本件未核定唯一来源计划" : plan.reason());
		var share = plan.shares().get(0);
		require(share.issueNo() != null && !share.issueNo().isBlank() && plan.unit() != null
				&& !plan.unit().isBlank(), "本件缺少来源计划号或基本单位");
		var piece = match.piece();
		return new MesReworkPieceSource.Proof(plan.inspectionId(), plan.tenantId(), factory, plan.sourceRequestId(),
				plan.taskCode(), plan.operationCode(), query.identifier(), piece.canonicalIdentifier(), piece.reportId(),
				piece.passId(), plan.unit(), share.issueNo(), share.allocationId(), plan.assignmentId());
	}

	private static MesReportQualityLinks.Origin link(MesInspectionGenRecordEntity record) {
		return new MesReportQualityLinks.Origin(record.getInspectionId(), record.getId(), record.getSourceRequestId(),
				record.getInspectionType(), record.getTaskCode(), record.getProduceTaskCode());
	}

	/** 在同一生产快照内核查计划归属及原待判库存，避免从同物料的其他报工凑一件。 */
	public MesReworkPieceSource.Handover reworkStock(MesReworkPieceSource.StockQuery command) {
		require(command != null && command.eventId() != null && command.eventId() > 0
				&& command.eventFingerprint() != null && command.eventFingerprint().matches("[0-9a-f]{64}"),
				"缺少本件原质量判定事件");
		var proof = reworkPieceSource(command.origin());
		var stock = reports.pendingReworkStock(command.origin(), command.eventId(), command.eventFingerprint(),
				Long.parseLong(proof.reportId()), proof.canonicalIdentifier(), proof.unit());
		require(stock != null, "请核对 MES 已应用本次质量判定，且原报工仍有唯一一件同码、同单位的锁定待判库存");
		return new MesReworkPieceSource.Handover(proof, stock);
	}

	private static void require(boolean valid, String message) {
		if (!valid) {
			throw new CheckedException(message);
		}
	}
}
