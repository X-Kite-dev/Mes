package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/** 批返工沿原工位实物签收启动实际生产，开工回执绑定唯一首段。 */
public final class MesBatchReworkStartDTO {

	private MesBatchReworkStartDTO() {
	}

	/** 正式工位接收之后的首次开工状态。 */
	public enum State {
		/** 原工位已接收，等待在该工位完成实际生产开工。 */
		WAIT_START,
		/** 已核定原实物，等待同事务真实开工。仅在服务内部使用。 */
		PREPARED,
		/** 原工单、工序、实际派工和生产首段已经同事务提交。 */
		STARTED
	}

	/**
	 * 按既有工位接收及当前实际工位办理首次开工。
	 * @param actionId 本次开工原动作 UUID，断线续办保持不变
	 * @param stationActionId 已提交的原工位点交 UUID
	 * @param worksiteCode 实际工位编码，必须与原点交和派工一致
	 */
	@Schema(description = "批返工首次开工命令")
	public record Command(String actionId, String stationActionId, String worksiteCode) {
	}

	/**
	 * 工位接收后的当前资格，或者原动作已提交的实际生产开工回执。
	 * @param tenantId 实际租户主键文本
	 * @param factoryCode 实际工厂编码
	 * @param workOrderId 返工工单主键文本
	 * @param workOrderCode 返工工单原号
	 * @param arrangeId 实际派工主键文本
	 * @param arrangeCode 实际派工编号
	 * @param operationId 实际生产工序任务主键文本
	 * @param operationCode 实际生产工序任务编号
	 * @param stationActionId 原工位接收 UUID
	 * @param workerCode 原派工指定执行员工工号
	 * @param worksiteCode 本次开工所在原接收工位编码
	 * @param quantity 原实物签收量文本
	 * @param unit 原判退实物计量单位
	 * @param state 原派工首次开工状态
	 * @param actionId 真实开工动作 UUID，待开工时为空
	 * @param actorId 真实开工操作人主键文本，待开工时为空
	 * @param segmentId 真实生产首段主键文本，开工前为空
	 * @param materialCheckId 同事务开工物料核验主键文本，开工前为空
	 * @param startedAt 原派工和首段共用的实际开工时间文本，开工前为空
	 * @param canStart 当前查询人是否是有开工权限的待开工派工员工
	 * @param mobileAllowed 原派工冻结的执行策略是否允许移动开工
	 */
	@Schema(description = "批返工首次实际开工回执")
	public record View(String tenantId, String factoryCode, String workOrderId, String workOrderCode,
			String arrangeId, String arrangeCode, String operationId, String operationCode, String stationActionId,
			String workerCode, String worksiteCode, String quantity, String unit, State state, String actionId,
			String actorId, String segmentId, String materialCheckId, String startedAt, boolean canStart,
			boolean mobileAllowed) {

		/** 只在读取时补充当前操作人资格和当初冻结的移动权限。 */
		public View withAccess(boolean allowed, boolean mobile) {
			return new View(tenantId, factoryCode, workOrderId, workOrderCode, arrangeId, arrangeCode,
					operationId, operationCode, stationActionId, workerCode, worksiteCode, quantity, unit, state,
					actionId, actorId, segmentId, materialCheckId, startedAt, allowed, mobile);
		}
	}
}
