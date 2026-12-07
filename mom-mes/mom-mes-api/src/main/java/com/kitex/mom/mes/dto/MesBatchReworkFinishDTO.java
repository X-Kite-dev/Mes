package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/** 数量批返工从原派工、原实物报工到正式生产完工的命令及回执。 */
public final class MesBatchReworkFinishDTO {

	private MesBatchReworkFinishDTO() {
	}

	/** 原首次开工与实际完工之间的业务状态。 */
	public enum State {
		/** 原判退实物尚有份额未完成实际报工。 */
		WAIT_REPORT,
		/** 全部已报工且产出保持待复检，允许接续办理正式完工。 */
		READY,
		/** 同一事务锁定了实际工时段和完工依据，仅供内部执行。 */
		PREPARED,
		/** 派工、工序及工单已完工，待复检产出已冻结。 */
		FINISHED
	}

	/**
	 * 指定原开工凭证办理一次实际完工。
	 * @param actionId 本次完工动作 UUID，弱网恢复必须沿用
	 * @param expectedStartActionId 已提交的原派工首次开工 UUID
	 */
	@Schema(description = "数量批返工完工命令")
	public record Command(String actionId, String expectedStartActionId) {
	}

	/**
	 * 同厂当前可办状态或已提交的首次原完工凭证。
	 * @param tenantId 实际租户主键文本
	 * @param factoryCode 原返工工厂编码
	 * @param workOrderId 原返工工单主键文本
	 * @param workOrderCode 原返工工单编号
	 * @param operationId 原派工工序任务主键文本
	 * @param operationCode 原派工工序任务编号
	 * @param arrangeId 实际派工主键文本
	 * @param arrangeCode 实际派工编号
	 * @param startActionId 派工有效的首次实际开工 UUID
	 * @param workerCode 原派工执行员工
	 * @param worksiteCode 原接收与开工的实际工位编码
	 * @param state 当前实际完工资格或已提交状态
	 * @param actionId 本次正式完工的动作 UUID，待完工时为空
	 * @param actorId 办理正式完工的用户主键文本，待完工时为空
	 * @param quantity 质量复核批准的原实物总量文本
	 * @param reportedQuantity 当前已经正式报工的数量文本
	 * @param remainingQuantity 未办理正式报工的原实物余量文本
	 * @param unit 批返工及待复检产出的基本计量单位
	 * @param finishEventId 实际派工生产完工事件主键文本，正式完工前为空
	 * @param segmentId 原开工时建立、完工时关闭的真实生产工时段主键文本
	 * @param finishedAt 实际完工本地时间，正式完工前不会公开
	 * @param reportCount 已登记的正式批返工报工笔数
	 * @param qualityHandoffState 完工后待复检状态，完工前为空
	 * @param canFinish 当前原派工员工是否有任一允许渠道的完工资格
	 * @param stationAllowed 原派工冻结策略是否开放固定工位
	 * @param mobileAllowed 原派工冻结策略是否开放移动终端
	 */
	@Schema(description = "批返工完工及待复检原件回执")
	public record View(String tenantId, String factoryCode, String workOrderId, String workOrderCode,
			String operationId, String operationCode, String arrangeId, String arrangeCode, String startActionId,
			String workerCode, String worksiteCode, State state, String actionId, String actorId, String quantity,
			String reportedQuantity, String remainingQuantity, String unit, String finishEventId, String segmentId,
			String finishedAt, Integer reportCount, String qualityHandoffState, boolean canFinish,
			boolean stationAllowed, boolean mobileAllowed) {

		/** 读取时补对应账号、状态和原派工渠道的实际资格。 */
		public View withAccess(boolean allowed, boolean station, boolean mobile) {
			return new View(tenantId, factoryCode, workOrderId, workOrderCode, operationId, operationCode,
					arrangeId, arrangeCode, startActionId, workerCode, worksiteCode, state, actionId, actorId,
					quantity, reportedQuantity, remainingQuantity, unit, finishEventId, segmentId, finishedAt,
					reportCount, qualityHandoffState, allowed, station, mobile);
		}
	}
}
