package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 扫母板或子板标签后查看同一原采集、原生产报工和实际拆板结果。主键及数量按文本传输。 */
public final class MesPanelTraceDTO {

	private MesPanelTraceDTO() {
	}

	/**
	 * 真实扫码候选。同码历史按原采集分列，子板可进一步定位到单个永久产出。
	 * @param surveyId 母板原采集 ID
	 * @param outputId 子板的永久产出 ID，扫母板代码时为空
	 * @param positionCode 命中子板的原板位，扫母板时代码为空
	 * @param panelCode 原采集冻结的规范母板码
	 * @param materialCode 原母板物料
	 * @param layoutCode 原工程布局编码
	 * @param surveyStatus 原采集状态，OBSERVED、CONFIRMED、REJECTED 或 CANCELLED
	 * @param observedAt 原现场采集时刻
	 */
	@Schema(description = "拼板扫码的原采集候选")
	public record Candidate(String surveyId, String outputId, String positionCode, String panelCode,
			String materialCode, String layoutCode, String surveyStatus, String observedAt) {
	}

	/**
	 * 当前实际组织下的一页扫码候选。
	 * @param tenantId 实际租户 ID 文本
	 * @param factoryCode 本次查询的实际授权工厂
	 * @param scanCode 本次核对的完整原扫码
	 * @param records 当前页各真实原采集
	 * @param hasMore 同一扫码还有下一页候选
	 */
	@Schema(description = "本厂拼板扫码候选")
	public record Search(String tenantId, String factoryCode, String scanCode, List<Candidate> records,
			boolean hasMore) {
	}

	/**
	 * 从母板采集原件核出的真实来源，数量为采集时刻的原库存量。
	 * @param stockId 被原采集引用的在制库存 ID
	 * @param sourceReportId 产生该库存的原报工 ID
	 * @param taskCode 原生产工单编码
	 * @param operationCode 原工序任务编码
	 * @param arrangeCode 原派工编码
	 * @param originalScanCode 生产原报工入口提交的码，未留原扫码的历史采用原报工规范码
	 * @param quantity 采集时的库存量文本
	 * @param unit 原库存单位
	 * @param reportAt 原报工发生时刻
	 */
	@Schema(description = "母板实际生产来源")
	public record Source(String stockId, String sourceReportId, String taskCode, String operationCode,
			String arrangeCode, String originalScanCode, String quantity, String unit, String reportAt) {
	}

	/**
	 * 原板位观察与该位真实拆板凭证。执行字段为空表示本位尚无拆板结果。
	 * @param positionCode 冻结布局原位编码
	 * @param presence 原现场观察 STOCKED、UNSTOCKED、MISSING 或 UNKNOWN
	 * @param materialCode 已执行时为实际产出物料，否则为原冻结规格已指定物料
	 * @param unit 实际产出或原冻结规格的原生计量单位
	 * @param executionId 含本位的实际拆板执行 ID
	 * @param executionRequestId 原转换请求号
	 * @param executionSurveyRequestId 本位实际消耗的原采集号，可来自同一原报工的另一次确认
	 * @param appliedAt 该轮实际拆板过账时刻
	 * @param outputId 本位的永久产出 ID，已确认缺位也保留
	 * @param childCode 实际生成的子板 SN；缺位、未出账时为空
	 * @param disposition 本位原结果 GOOD、NG、SCRAP 或 MISSING，未过账时为空
	 * @param quantity 原输出数量，缺位为真实零，未出账为空
	 * @param stockId 原产出实际出生库存，报废、缺位或未出账时为空
	 * @param birthFlowId 原产出实际入库流水，报废、缺位或未出账时为空
	 */
	@Schema(description = "拼板逐位的原观察与正式拆板结果")
	public record Position(String positionCode, String presence, String materialCode, String unit, String executionId,
			String executionRequestId, String executionSurveyRequestId, String appliedAt, String outputId, String childCode, String disposition,
			String quantity, String stockId, String birthFlowId) {
	}

	/**
	 * 同一实际组织的一块原母板。工程标识沿原采集冻结，板位保存所有部分拆板结果。
	 * @param tenantId 实际租户 ID 文本
	 * @param factoryCode 实际工厂
	 * @param panel 原母板及可选的子板定位
	 * @param surveyRequestId 首次采集的永久请求号
	 * @param standardId 当时批准的工程标准 ID
	 * @param observer 现场采集人账号
	 * @param confirmer 现场异人确认账号，仅确认后存在
	 * @param confirmedAt 原异人确认时刻
	 * @param sources 各真实库存和生产报工来源
	 * @param positions 原布局及真实逐位产出，以工程顺序展示
	 */
	@Schema(description = "原母板和全部子板的拆板追溯")
	public record Detail(String tenantId, String factoryCode, Candidate panel, String surveyRequestId,
			String standardId, String observer, String confirmer, String confirmedAt, List<Source> sources,
			List<Position> positions) {
	}

	/**
	 * 已通过实际回执、隔离扣减和放行入库三方核验的整件子板放行。
	 * @param qualityCaseId 此板位原转换不良案件 ID
	 * @param receiptId 异岗 VERIFY_PASS 放行回执 ID
	 * @param requestId 原放行永久请求号
	 * @param stockId 放行时独立新生的子板库存 ID
	 * @param birthFlowId 放行入库流水 ID
	 */
	@Schema(description = "实际异岗放行及子板库存凭证")
	public record QualityRelease(String qualityCaseId, String receiptId, String requestId, String stockId,
			String birthFlowId) {
	}

	/**
	 * 同一子板每次首道续站报工的实物履历。批准冲销后原报工及扣减永久保留。
	 * @param reportId 首道续站原报工 ID
	 * @param requestId 该次成功报工的原请求号
	 * @param arrangeCode 当次实际派工编码
	 * @param reportAt 当次报工发生时刻
	 * @param stockId 实际扣减及归还的原库存 ID
	 * @param outFlowId 该库存整件扣减流水 ID
	 * @param restoreFlowId 批准冲销后的同库存归还流水 ID；未冲销时为空
	 * @param reverseRequestNo 批准冲销的申请单号；未冲销时为空
	 * @param taskCode 实际完成首次接续的工单编码
	 * @param sourceTaskCode 跨物料时产生该子板的母板生产工单编码，同工单续站为空
	 * @param outputSpecKey 跨物料时原工程的冻结子板规格键
	 * @param equivalentQuantity 跨物料时原一件子板对应的冻结共同当量，十进制文本
	 * @param equivalentUnit 跨物料时原共同计量单位
	 */
	@Schema(description = "子板续站与原件归还履历")
	public record ChildPass(String reportId, String requestId, String arrangeCode, String reportAt, String stockId,
			String outFlowId, String restoreFlowId, String reverseRequestNo, String taskCode, String sourceTaskCode,
			String outputSpecKey, String equivalentQuantity, String equivalentUnit) {
	}

	/**
	 * 精确子板续站凭证，包含当前可查的整件验放及一页实际过站历史。
	 * @param tenantId 已核实际租户 ID 文本
	 * @param factoryCode 已核实际工厂
	 * @param surveyId 本次选中的原母板采集 ID 文本
	 * @param outputId 本次选中板位的永久产出 ID 文本
	 * @param available 当前库是否已部署第 509 节续站账
	 * @param release 可核到的原整件放行凭证；直接良品或尚无放行依据时为空
	 * @param records 本页按实际报工时间倒序的原件凭证
	 * @param hasMore 同一子板是否还有更早履历
	 */
	@Schema(description = "同一子板的原验放和续站凭证")
	public record Continuation(String tenantId, String factoryCode, String surveyId, String outputId, boolean available,
			QualityRelease release, List<ChildPass> records, boolean hasMore) {
	}
}
