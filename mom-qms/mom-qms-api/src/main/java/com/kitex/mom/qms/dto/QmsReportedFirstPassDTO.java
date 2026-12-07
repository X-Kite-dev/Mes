package com.kitex.mom.qms.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/** 按原报工时间统计首判总体，保留原报工单位及每笔原单的核实状态。 */
public final class QmsReportedFirstPassDTO {

	private QmsReportedFirstPassDTO() {
	}

	/**
	 * @param tenantId 当前实际租户主键文本
	 * @param factoryCode 当前已授权的实际工厂
	 * @param orderCode 原工单编码
	 * @param routeNodeCode 原冻结稳定节点编码
	 * @param productCode 原工单产品编码
	 * @param unit 历史工程冻结的总体数量单位
	 * @param reportedFrom 报工时间窗口起点，包含该时刻
	 * @param reportedTo 报工时间窗口终点，不包含该时刻
	 * @param observedAt 本次一致性读取的服务器 UTC 观察时刻
	 * @param state READY 表示总体和首判完整，PARTIAL 表示仍有待核，EMPTY 表示没有有效总体
	 * @param totals 同一原单位内的总体与分类数量
	 * @param rows 有效、待核和已排除的原报工明细
	 * @param groups 对同一批原行分别按班次、产线或两者分组，旧库未安装时省略
	 */
	@JsonInclude(JsonInclude.Include.ALWAYS)
	public record View(String tenantId, String factoryCode, String orderCode, String routeNodeCode, String productCode,
				String unit, String reportedFrom, String reportedTo, String observedAt, String state, Totals totals,
				List<Row> rows, @JsonInclude(JsonInclude.Include.NON_NULL) List<DimensionGroup> groups) {
	}

	/** 同一个报工范围内可按原派工班次、原产线和组合查证。 */
	public enum Dimension {
		SHIFT,
		LINE,
		SHIFT_LINE
	}

	/**
	 * @param dimension 所用归属维度
	 * @param shiftCode 原派工班次编码，本组未使用班次或无法确认时为空
	 * @param shiftName 原派工班次名称，原名称缺证或多版本不一致时为空
	 * @param lineCode 原产线编码，本组未使用产线或无法确认时为空
	 * @param lineName 原产线名称，原名称缺证或多版本不一致时为空
	 * @param lineId 原工程冻结产线主键文本，用于区分历史同码产线
	 * @param state READY 为本组总体和首判可核算，PARTIAL 为待核，EMPTY 为无有效报工
	 * @param totals 本组已经归属的数量及可核比例，单位沿同一原工单
	 * @param rowCount 本组明细笔数，包含已排除的原件
	 * @param assignmentPendingCount 可能属于本组但还未确认归属的有效笔数，未归属组计本组待归属笔数
	 * @param overlapPendingCount 其他组可能相关的未证互斥直报不良笔数
	 */
	@JsonInclude(JsonInclude.Include.ALWAYS)
	public record DimensionGroup(Dimension dimension, String shiftCode, String shiftName, String lineCode, String lineName,
				@JsonInclude(JsonInclude.Include.NON_NULL) String lineId,
				String state, Totals totals, int rowCount, int assignmentPendingCount, int overlapPendingCount) {
	}

	/**
	 * @param shiftCode 已核实的原派工班次编码，缺来源时为空
	 * @param shiftName 原派工保存的班次名称，可空
	 * @param lineCode 已核实的原产线编码，缺来源时为空
	 * @param lineName 原工程保存的产线名称，可空
	 * @param worksiteCode 已核实的原报工实际工位编码，可空
	 * @param shiftSource 班次归属证据类型，班次待核时为空
	 * @param lineSource 产线归属证据类型，产线待核时为空
	 * @param shiftReason 原班次待核原因，班次已证时可空
	 * @param lineReason 原产线待核原因，产线已证时可空
	 * @param shiftReferenceId 原派工或过站等班次证据主键文本，可空
	 * @param lineReferenceId 原报工实际工位证据主键文本，可空
	 * @param lineId 原工程冻结产线主键文本，产线待核时为空
	 */
	@JsonInclude(JsonInclude.Include.ALWAYS)
	public record Attribution(String shiftCode, String shiftName, String lineCode, String lineName, String worksiteCode,
				String shiftSource, String lineSource, String shiftReason, String lineReason,
				String shiftReferenceId, String lineReferenceId, @JsonInclude(JsonInclude.Include.NON_NULL) String lineId) {
	}

	/**
	 * 各数量按工单原单位传十进制文本，无法完整核定时保留空值。
	 *
	 * @param totalQuantity 无重复归属疑问时的有效实物总体量
	 * @param verifiedQuantity 已核实通过、检验不合格及可归入总体的直接生产不良量之和
	 * @param firstPassed 已核实的原首次检验通过量
	 * @param inspectionFailed 已核实的原首次检验不合格量
	 * @param directDefect 可核实的直接生产不良声明量，含待核实物归属的有效不良原单
	 * @param unresolvedQuantity 在总体数量已知时尚未核实首过的量
	 * @param coverage 已核实量除以有效实物总体量，零或未知分母为空
	 * @param firstPassYield 完整实物总体首过率，零或未知分母为空
	 * @param unresolvedCount 未纳入严格首判覆盖的原单笔数，含免检及待核原单
	 * @param declaredQuantity 可核实原报工与直接不良的声明量之和，不推断其单位之间的实物互斥性
	 * @param exemptQuantity 有原免检依据的报工声明量
	 * @param reportedYield 首检通过量及免检量之和除以报工声明量，仅在分类证据完整时返回
	 */
	@JsonInclude(JsonInclude.Include.ALWAYS)
	public record Totals(String totalQuantity, String verifiedQuantity, String firstPassed, String inspectionFailed,
				String directDefect, String unresolvedQuantity, String coverage, String firstPassYield, int unresolvedCount,
				String declaredQuantity, String exemptQuantity, String reportedYield) {
	}

	/**
	 * @param sourceKind REPORT 为原正常报工，NG 为原直接生产不良
	 * @param reportId 原报工主键文本，须与来源类型一并使用
	 * @param requestId 原报工永久请求号，历史未留存时为空
	 * @param arrangeCode 原派工编码，旧原单缺失时为空
	 * @param reportedAt 原报工入选时刻，本地整秒
	 * @param mode 原报工对象模式，来源不明时为空
	 * @param unit 该笔原报工数量单位，历史未证时为空
	 * @param quantity 原单核对量，排除行保留原量，历史未证时为空
	 * @param state INSPECTION、EXEMPT、DIRECT_NG 为已核实，DIRECT_NG_UNMATCHED、PENDING、UNKNOWN 为待核，EXCLUDED 为已排除
	 * @param inspectionTaskId 可唯一关联的原检验任务主键文本，未建立时为空
	 * @param firstPassed 首次检验通过量，免检行显示免检量，待核或排除时为空
	 * @param firstFailed 首次检验不合格量或直接生产不良量，待核或排除时为空
	 * @param reason 该笔报工未计入已核实总体的依据，已核实可为空
	 * @param identifier 已冻结的原流转卡码、原包装码或原规范单件码，无真实来源时省略
	 * @param packageIdentifier 包装逐件的原待装外箱码，非包装逐件或无真实装载凭证时省略
	 * @param inspectionEventId 已核实的首次正式判定原事件主键文本，未核实首判时省略
	 * @param inspectionPieceId 同一正式事件核对的 QMS 逐件样本身份，未核实首判时省略
	 * @param attribution 原派工与实际工位的归属凭证，旧库未安装时省略
	 */
	@JsonInclude(JsonInclude.Include.ALWAYS)
	public record Row(String sourceKind, String reportId, String requestId, String arrangeCode, String reportedAt,
				String mode, String unit, String quantity, String state, String inspectionTaskId, String firstPassed,
				String firstFailed, String reason, @JsonInclude(JsonInclude.Include.NON_NULL) String identifier,
				@JsonInclude(JsonInclude.Include.NON_NULL) String packageIdentifier,
				@JsonInclude(JsonInclude.Include.NON_NULL) String inspectionEventId,
				@JsonInclude(JsonInclude.Include.NON_NULL) String inspectionPieceId,
				@JsonInclude(JsonInclude.Include.NON_NULL) Attribution attribution) {
	}
}
