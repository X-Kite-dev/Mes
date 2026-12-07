package com.kitex.mom.qms.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDate;
import java.util.List;

/** 生产质量损失的发生期查询合同。各阶段、各原单位分别核算，数量和原单主键均以文本传输。 */
public final class QmsProductionQualityLossDTO {

	private QmsProductionQualityLossDTO() {
	}

	/** 生产直报、工序检验发现、实际返工和实际报废四类原事实。 */
	public enum Kind {
		DIRECT_NG, INSPECTION_NG, REWORK, SCRAP
	}

	/** POST 计入原业务发生日，REVERSE 计入真正完成逆向的发生日。 */
	public enum Direction {
		POST, REVERSE
	}

	/** 按北京时间开始日和结束日查询，两端均含。可选编码均为当前工厂的精确原编码。 */
	public record Scope(
			/** 开始业务日期。 */ LocalDate from,
			/** 结束业务日期。 */ LocalDate to,
			/** 原工单编码。 */ String orderCode,
			/** 原工序任务编码。 */ String operationCode,
			/** 原派工班次编码。 */ String shiftCode,
			/** 所选事实类型，空表示全部。 */ Kind kind,
			/** 原原因编码，空表示全部或未分类。 */ String reasonCode,
			/** 下钻的原动作业务日，须位于开始日和结束日之间。 */ LocalDate occurredDay,
			/** 下钻的原计量单位，空表示各单位。 */ String unit,
			/** 只查未冻结原因的动作，选择具体原因时不可用。 */ Boolean unclassified) {
	}

	/** 同阶段、同原单位的已核实发生量、逆向量及净量。 */
	public record Total(
			/** 原事实类型。 */ Kind kind,
			/** 原报工或处置单位。 */ String unit,
			/** 本期正向实物量。 */ String posted,
			/** 本期实际逆向量，正数文本。 */ String reversed,
			/** 正向减逆向，允许负值。 */ String net) {
	}

	/** 本地自然日内的已核实量，分原业务阶段和单位。 */
	public record Day(
			/** 原动作实际发生的业务日期。 */ LocalDate day,
			/** 原事实类型。 */ Kind kind,
			/** 原报工或处置单位。 */ String unit,
			/** 当日正向实物量。 */ String posted,
			/** 当日实际逆向量，正数文本。 */ String reversed,
			/** 正向减逆向，允许负值。 */ String net) {
	}

	/** 可按原原因编码查看已核实量，缺编码的事实归到未分类。 */
	public record Reason(
			/** 原事实类型。 */ Kind kind,
			/** 原报工或处置单位。 */ String unit,
			/** 冻结原原因编码，未分类时为空。 */ String reasonCode,
			/** 原原因显示名称，未记录时为空。 */ String reasonLabel,
			/** 正向实物量。 */ String posted,
			/** 实际逆向量，正数文本。 */ String reversed,
			/** 正向减逆向，允许负值。 */ String net,
			/** 有数量依据的原业务动作笔数，含逆向。 */ int occurrences) {
	}

	/** 某一原始动作的日期、范围、实际数量和原号。 */
	public record Row(
			/** 原账类别，用于区分相同数字的不同域主键。 */ String source,
			/** 原始报工、检验判定或处置来源主键。 */ String originalId,
			/** 本行正向或逆向业务动作的独立主键。 */ String eventId,
			/** 原事实类型。 */ Kind kind,
			/** 原动作方向。 */ Direction direction,
			/** 本地实际业务时刻，ISO 日期时间。 */ String happenedAt,
			/** 原生产工单。 */ String orderCode,
			/** 原工序任务。 */ String operationCode,
			/** 原派工班次，无法唯一归属时为空。 */ String shiftCode,
			/** 原物料编码。 */ String materialCode,
			/** 原量计量单位，缺依据为空。 */ String unit,
			/** 本动作实物量的正数文本，待核时为空。 */ String quantity,
			/** 可追溯的原原因编码。 */ String reasonCode,
			/** 可追溯的原原因名称。 */ String reasonLabel,
			/** 对应原工序质检任务主键。 */ String inspectionTaskId,
			/** 对应原不合格品单主键。 */ String ncrId,
			/** 原请求或原单号。 */ String refNo,
			/** 不能计入汇总的实际缺口。 */ String issue,
			/** 同一检验事件和原实物份额的可读凭证。 */
			@JsonInclude(JsonInclude.Include.NON_NULL) Evidence evidence) {
	}

	/**
	 * @param reportId 可唯一核定的 MES 原正常生产报工主键文本。未实际受理、来源待核时为空
	 * @param inspectionEventId 检验不良取本次正式判定，返工取明确关联的原正式判定，均为主键文本
	 * @param inspectionPieceId 原判定采用的逐件采样主键文本，数量场景为空
	 * @param identifier 同一判定实际采用的规范单件码或原载具码，旧原件可空
	 * @param basis 检验按逐件、原报工或任务区分。返工按逐件、整批或待核任务区分
	 * @param applicationId 可核逐件返工原申请主键文本
	 * @param applicationRequestId 可核逐件返工原申请请求号
	 * @param reworkReportId 同一次实际返工完成使用的报工主键文本
	 * @param reworkTaskId 本次实际返工工单主键文本
	 * @param reworkOrderCode 本次返工工单原编码
	 * @param completionRequestId 本次正向完工保存的正式请求编号，退回时沿原完工
	 * @param completionVersion 本次完工的冻结版本文本，旧首次完工为零
	 * @param outflowId 本次实物动作的出库流水主键文本
	 * @param inflowId 本次实物动作的入库流水主键文本
	 * @param returnRequestId 受控退回的 MES 审批单主键文本，完工时为空
	 * @param reinspectionTaskId 本轮完工唯一关联的原复检任务主键文本
	 * @param reinspectionEventId 本轮已证明的实际复检 RESULT 主键文本，未判定时为空
	 * @param completionEventId 本轮可核的批返工派工完工事件主键文本
	 * @param dispositionReceiptId 同一原判定及原返工下达所用的质量处置回执主键文本
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record Evidence(String reportId, String inspectionEventId, String inspectionPieceId, String identifier, String basis,
				String applicationId, String applicationRequestId, String reworkReportId, String reworkTaskId, String reworkOrderCode,
				String completionRequestId, String completionVersion, String outflowId, String inflowId, String returnRequestId,
				String reinspectionTaskId, String reinspectionEventId, String completionEventId, String dispositionReceiptId) {
	}

	/** 同一权限和数据库快照下的总体、按日趋势和当前页原件。 */
	public record View(
			/** 当前实名租户。 */ String tenantId,
			/** 当前实际授权的工厂。 */ String factoryCode,
			/** 本次已生效范围。 */ Scope scope,
			/** 取数时刻，ISO 带时区。 */ String observedAt,
			/** 当前页原件。 */ List<Row> rows,
			/** 完整范围的原件总数，含待核。 */ int total,
			/** 从 1 起算的当前页。 */ int page,
			/** 每页条数。 */ int size,
			/** 原数量不能核实的动作笔数。 */ int pendingCount,
			/** 全量同阶段、同单位的已核实汇总。 */ List<Total> totals,
			/** 全量已核实的每日趋势。 */ List<Day> days,
			/** 按各阶段、各单位独立排序的原因排行。 */ List<Reason> reasons) {
	}
}
