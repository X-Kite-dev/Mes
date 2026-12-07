package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 数量批返工的原来源选择、实际报工与待复检库存回执。 */
public final class MesBatchReworkReportDTO {

	private MesBatchReworkReportDTO() {
	}

	/** 原工位开工后可报量或原动作的实际提交状态。 */
	public enum State {
		/** 已在原工位开工，尚有可执行的原判退实物份额。 */
		READY,
		/** 原批准的实物已全部报工，仍可查原回执。 */
		DEPLETED,
		/** 本事务正核定原实物并写入正式报工。仅在服务内部使用。 */
		PREPARED,
		/** 报工、待复检产出和原判退库存扣减已经一并登记。 */
		REPORTED
	}

	/**
	 * 以相同动作号重试原批返工报工，数量由各来源份额合计。
	 * @param actionId 本次报工动作 UUID，也是正式报工请求号
	 * @param expectedStartActionId 已提交的原派工开工动作 UUID
	 * @param parts 从原判退实物凭证选择的正整数份额
	 */
	@Schema(description = "数量批返工报工命令")
	public record Command(String actionId, String expectedStartActionId, List<Part> parts) {
	}

	/**
	 * 本次从一份已批准的原实物凭证取用的量。
	 * @param sourceOrdinal 原质量复核冻结的来源序号文本
	 * @param stockId 质量处置生成并保留的判退库存主键文本
	 * @param quantity 按原凭证单位计算的正整数文本
	 */
	@Schema(description = "本次返工选择的原库存份额")
	public record Part(String sourceOrdinal, String stockId, String quantity) {
	}

	/**
	 * 原凭证与当前可用余额，用于同一批次选择和追溯。
	 * @param sourceOrdinal 原来源序号文本
	 * @param stockId 质量处置后的原判退库存主键文本
	 * @param originalStockId 原报工产出的库存主键文本
	 * @param reportId 原始报工主键文本
	 * @param issueId 原来源计划主键文本，手工工单来源可空
	 * @param issueNo 原来源计划编号，无原来源计划时为空
	 * @param approvedQuantity 质检复核批准的原凭证数量文本
	 * @param remainingQuantity 原凭证当前可用于返工报工的数量文本
	 * @param unit 原凭证计量单位
	 * @param verificationMode 原工位点交的实物核对方式
	 * @param verificationCode 原工位点交使用的现场凭证或载具编码
	 * @param originalReportMode 原判退产出的报工对象模式
	 */
	@Schema(description = "批返工当前原来源余额")
	public record SourceShare(String sourceOrdinal, String stockId, String originalStockId, String reportId,
			String issueId, String issueNo, String approvedQuantity, String remainingQuantity, String unit,
			String verificationMode, String verificationCode, String originalReportMode) {
	}

	/**
	 * 本笔报工在原判退库存的实际扣减流水。
	 * @param stockId 本次实际扣减的判退库存主键文本
	 * @param originalStockId 原报工产出库存主键文本
	 * @param reportId 原始报工主键文本
	 * @param flowId 实际扣减流水主键文本
	 * @param beforeQuantity 本次扣减前库存量文本
	 * @param afterQuantity 本次扣减后库存量文本
	 * @param quantity 本次按库存基本单位实际扣减的正整数文本
	 */
	@Schema(description = "批返工原库存实际出库凭证")
	public record StockDebit(String stockId, String originalStockId, String reportId, String flowId,
			String beforeQuantity, String afterQuantity, String quantity) {
	}

	/**
	 * 当前同一派工已登记的近期报工，用于查询原动作。
	 * @param actionId 正式报工原动作 UUID
	 * @param reportId 实际报工主键文本
	 * @param quantity 实际待复检产出数量文本
	 * @param reportedAt 原生报工业务时间，使用当地时间文本
	 */
	@Schema(description = "批返工近期报工")
	public record RecentReport(String actionId, String reportId, String quantity, String reportedAt) {
	}

	/**
	 * 同租户工厂下的原来源现状或本次实际生产凭证。
	 * @param tenantId 当前认证租户主键文本
	 * @param factoryCode 实际返工工厂编码
	 * @param workOrderId 原返工工单主键文本
	 * @param workOrderCode 原返工工单编号
	 * @param arrangeId 实际派工主键文本
	 * @param arrangeCode 实际派工编号
	 * @param operationId 原派工的实际工序主键文本
	 * @param operationCode 实际工序任务编号
	 * @param startActionId 派工已生效的首次开工 UUID
	 * @param workerCode 原实际派工员工工号
	 * @param worksiteCode 原工位接收及开工工位编码
	 * @param reportMode 当前执行的数量报工对象模式
	 * @param stationAllowed 原派工冻结策略是否开放固定工位人工报工
	 * @param mobileAllowed 控制当前派工冻结的移动人工报工资格
	 * @param state 当前可报量或原动作结果的业务状态
	 * @param actionId 报工动作 UUID，当前观察时为空
	 * @param actorId 实际报工员工账号主键文本，当前观察时为空
	 * @param quantity 本次待复检产出数量文本，当前观察时为空
	 * @param remainingQuantity 以原凭证单位计算的可报余额文本
	 * @param unit 返工产出及原实物凭证的基本计量单位
	 * @param parts 本次提交冻结的原来源份额，当前观察时为空
	 * @param sourceShares 当前原批准来源及余额，原动作查询时为空
	 * @param reportId 实际报工主键文本，正式提交前为空
	 * @param outputStockId 本次真实待复检产出的线边库存主键文本
	 * @param outputFlowId 本次真实待复检产出的线边入库流水主键文本
	 * @param reportedAt 实际报工业务时间，使用当地时间文本
	 * @param stockDebits 本次实际扣减的原库存凭证，正式提交前为空
	 * @param recentReports 当前已登记的最近报工，原动作查询时为空
	 * @param canReport 当前账号是否有权限且当前派工有可选择的余额
	 */
	@Schema(description = "数量批返工实际报工回执")
	public record View(String tenantId, String factoryCode, String workOrderId, String workOrderCode,
			String arrangeId, String arrangeCode, String operationId, String operationCode, String startActionId,
			String workerCode, String worksiteCode, String reportMode, boolean stationAllowed, boolean mobileAllowed,
			State state, String actionId, String actorId, String quantity, String remainingQuantity, String unit, List<Part> parts,
			List<SourceShare> sourceShares, String reportId, String outputStockId, String outputFlowId,
			String reportedAt, List<StockDebit> stockDebits, List<RecentReport> recentReports, boolean canReport) {

		/** 查询时补经认证的当前账号资格及原派工冻结的移动策略。 */
		public View withAccess(boolean allowed, boolean station, boolean mobile) {
			return new View(tenantId, factoryCode, workOrderId, workOrderCode, arrangeId, arrangeCode,
					operationId, operationCode, startActionId, workerCode, worksiteCode, reportMode, station, mobile,
					state, actionId, actorId, quantity, remainingQuantity, unit, parts, sourceShares, reportId,
					outputStockId, outputFlowId, reportedAt, stockDebits, recentReports, allowed);
		}
	}
}
