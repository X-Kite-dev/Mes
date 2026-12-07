package com.kitex.mom.qms.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/** 末序实物的终局质量与独立库存凭证，精确数量及业务主键按文本传输。 */
public final class QmsTerminalFinalQualityDTO {

	private QmsTerminalFinalQualityDTO() {
	}

	/**
	 * @param contract 接口契约版本
	 * @param tenantId 当前实际租户主键文本
	 * @param factoryCode 当前已授权工厂
	 * @param orderId 原生产工单主键文本
	 * @param orderCode 原生产工单编码
	 * @param operationId 实际冻结末序任务主键文本
	 * @param operationCode 实际冻结末序任务编码
	 * @param routeNodeCode 工单冻结的稳定路线节点
	 * @param productCode 工单实际生产物料
	 * @param unit 工单冻结的原报工计量单位
	 * @param reportedFrom 报工受理时间窗口起点，包含该时刻
	 * @param reportedTo 报工受理时间窗口终点，不包含该时刻
	 * @param observedAt 同一数据库快照的 UTC 观察时刻
	 * @param state READY 已核清，PARTIAL 有待定或待核，EMPTY 无有效原件
	 * @param totals 同一原单位的数量及可核终局率
	 * @param rows 原报工、直报不良及其质量原件
	 * @param dataGaps 影响核账的证据缺口和读取能力说明
	 */
	@JsonInclude(JsonInclude.Include.ALWAYS)
	public record View(String contract, String tenantId, String factoryCode, String orderId, String orderCode,
				String operationId, String operationCode, String routeNodeCode, String productCode, String unit,
				String reportedFrom, String reportedTo, String observedAt, String state, Totals totals,
				List<Row> rows, List<String> dataGaps) {
	}

	/**
	 * 各数量按原报工单位精确传输。部分原件的份额不明时，只保留已核量。
	 * @param totalQuantity 无重叠或未知份额时的有效分母
	 * @param qualifiedQuantity 已核实际最终合格量
	 * @param rejectedQuantity 有正式实际终止处置凭证的量
	 * @param exceptionQuantity 已核例外接收量，参与分母
	 * @param pendingQuantity 待质检、返工或处置的已知量
	 * @param unverifiedQuantity 待核量中的同单位已知部分
	 * @param excludedQuantity 正式冲销或已证退回重过站的同单位原量
	 * @param declaredQuantity 有效候选中可读取的同单位原声明量，可能存在重叠
	 * @param finalYield 完整且非零分母的严格最终合格率，按零至一传输
	 * @param unresolvedCount 含待定或待核份额的原单笔数
	 */
	@JsonInclude(JsonInclude.Include.ALWAYS)
	public record Totals(String totalQuantity, String qualifiedQuantity, String rejectedQuantity, String exceptionQuantity,
				String pendingQuantity, String unverifiedQuantity, String excludedQuantity, String declaredQuantity,
				String finalYield, int unresolvedCount) {
	}

	/**
	 * @param sourceKind REPORT 原正常报工，NG 原直接生产不良
	 * @param reportId 原报工主键文本，须与来源类型共同定位
	 * @param requestId 原永久请求号，历史缺少时为空
	 * @param arrangeCode 原派工编码，无法定位时为空
	 * @param reportedAt 本地报工受理时间，时间缺证时为空
	 * @param mode 该报工保存的对象模式，缺证时为空
	 * @param identifier 原规范单件、卡或箱编码，缺证时为空
	 * @param packageIdentifier 包装逐件的原外箱编码，按初次装载追溯
	 * @param unit 该笔原报工计量单位，缺证时为空
	 * @param quantity 该笔原量或可核有效量，按该笔单位
	 * @param state 单一份额分类或 MIXED 混合分类
	 * @param reason 原件待核或业务分类原因
	 * @param buckets 同一原件的互斥质量份额，无可核量时为空列表
	 * @param transfer 原 MES 线边记账凭证，独立于质量结论
	 * @param inspectionStages 原报工冻结的普通应检阶段，明确免检时为空数组，无法核对或不适用时为空值
	 */
	@JsonInclude(JsonInclude.Include.ALWAYS)
	public record Row(String sourceKind, String reportId, String requestId, String arrangeCode, String reportedAt,
				String mode, String identifier, String packageIdentifier, String unit, String quantity, String state,
				String reason, List<Bucket> buckets, Transfer transfer, List<InspectionStage> inspectionStages) {
	}

	/**
	 * @param stage 原报工冻结的 FIRST、MIDDLE 或 LAST
	 * @param state 当前原任务的追溯状态，独立于原实物的最终质量份额
	 * @param reason 尚待生成、核对或应用的原因；已核当前应用时可为空
	 * @param tasks 能确认归属同一报工和阶段的任务，未核归属的任务不显示编号
	 */
	@JsonInclude(JsonInclude.Include.ALWAYS)
	public record InspectionStage(String stage, String state, String reason, List<InspectionStageTask> tasks) {
	}

	/**
	 * @param taskId 已核同一原报工阶段的 QMS 任务主键
	 * @param sourceRequestId MES 原报检申请号，具有原件查看权限时提供
	 * @param qmsStatus 当前 QMS 原任务状态
	 * @param qmsResult 当前 QMS 原任务结果，尚无结果时为空
	 * @param state 待结果、待应用、已应用、已作废或待核
	 * @param reason 当前证据缺口或后续事项
	 * @param eventId 当前正式检验原事件主键，具有原件查看权限时提供
	 * @param eventType 当前正式事件动作，具有原件查看权限时提供
	 * @param occurredAt 该事件发生的 UTC 时刻，具有原件查看权限时提供
	 * @param applicationId 当前同一事件的 MES 正式应用主键，具有原件查看权限时提供
	 */
	@JsonInclude(JsonInclude.Include.ALWAYS)
	public record InspectionStageTask(String taskId, String sourceRequestId, String qmsStatus, String qmsResult,
				String state, String reason, String eventId, String eventType, String occurredAt, String applicationId) {
	}

	/**
	 * @param state QUALIFIED、FINAL_REJECTED、EXCEPTION_ACCEPTED、PENDING、UNVERIFIED 或 EXCLUDED
	 * @param quantity 该分类的量，沿原报工单位
	 * @param reason 业务分类原因或需要补齐的证据
	 * @param inspectionTaskId 该份额正式检验任务主键
	 * @param qualityEventId 该份额正式质量结果原事件主键
	 * @param reworkReportId 对应轮次实际返工报工主键
	 * @param completionVersion 实际返工完工世代文本
	 * @param dispositionReceiptId 实际处置回执主键，有原案查看权限时提供
	 * @param verificationReceiptId 异岗验证回执主键，有原案查看权限时提供
	 */
	@JsonInclude(JsonInclude.Include.ALWAYS)
	public record Bucket(String state, String quantity, String reason, String inspectionTaskId, String qualityEventId,
				String reworkReportId, String completionVersion, String dispositionReceiptId, String verificationReceiptId) {
	}

	/**
	 * @param state VERIFIED 原记账可核，PENDING 尚缺原凭证，UNVERIFIED 取证存在冲突或不可用
	 * @param quantity 同一原报工的初次 MES 线边库发生量，沿原单位
	 * @param reportBirthId 生产原件出生凭证主键
	 * @param stockId 原线边库存主键
	 * @param flowId 初次实际入库流水主键
	 * @param movedAt MES 初次原流水记账的本地时间
	 * @param issue 凭证暂不可用的原因
	 */
	@JsonInclude(JsonInclude.Include.ALWAYS)
	public record Transfer(String state, String quantity, String reportBirthId, String stockId, String flowId,
				String movedAt, String issue) {
	}
}
