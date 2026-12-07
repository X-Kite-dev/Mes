package com.kitex.mom.mes.dto;

import com.kitex.mom.mes.dto.MesBatchReworkInputDTO.Check;
import com.kitex.mom.mes.dto.MesBatchReworkInputDTO.Line;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 派工员工在实际工位接收原判退实物，签收后仍沿原质量隔离和领用依据。 */
public final class MesBatchReworkStationDTO {

	private MesBatchReworkStationDTO() {
	}

	/** 工位接收及实际派工的当前状态。 */
	public enum State {
		/** 正式派工已分配本次隔离实物，执行员工待到站点收。 */
		WAIT_RECEIVE,
		/** 已核定原实物且等待同事务派工接收，仅供内部使用。 */
		PREPARED,
		/** 实际工位签收的原件和原派工接收已在同一事务提交。 */
		RECEIVED
	}

	/**
	 * 派工员工确认实际工位和全部原判退实物。
	 * @param actionId 本次工位接收的原动作 UUID，网络恢复时沿用
	 * @param worksiteCode 原派工指定且本次实际接收的工位编码
	 * @param checks 逐笔实际点收原件，记录数量和本站扫描或实际点交凭证
	 */
	@Schema(description = "批返工实物到站接收命令")
	public record Command(String actionId, String worksiteCode, List<Check> checks) {
	}

	/**
	 * 同实际派工的当前接收资格或不可变原动作回执。
	 * @param tenantId 当前实际租户主键文本
	 * @param factoryCode 当前实际工厂编码
	 * @param workOrderId 返工工单主键文本
	 * @param workOrderCode 返工工单原号
	 * @param arrangeId 实际派工主键文本
	 * @param arrangeCode 实际派工编号
	 * @param dispatchRequestId 原正式派工配额命令号
	 * @param issueActionId 批返工工单实际下达动作 UUID
	 * @param state 当前派工的实物接收状态
	 * @param actionId 工位原接收动作 UUID，待接收时为空
	 * @param actorId 实际签收人员主键文本，待接收时为空
	 * @param workerCode 原派工员工工号
	 * @param worksiteCode 原派工指定且本次实际签收的工位编码
	 * @param receivedAt 签收时间，待接收时为空，使用含时区的时间文本
	 * @param quantity 本次到站须接收的合计数量文本
	 * @param unit 原质量批准的计量单位
	 * @param inputs 工单已占用的逐笔判退原件
	 * @param checks 工位签收的逐笔现场实际数量及凭证，待接收时为空
	 * @param canReceive 当前查询账号持有原派工接收权限且为待接收的实际派工员工
	 */
	@Schema(description = "批返工实物到站接收回执")
	public record View(String tenantId, String factoryCode, String workOrderId, String workOrderCode,
			String arrangeId, String arrangeCode, String dispatchRequestId, String issueActionId, State state,
			String actionId, String actorId, String workerCode, String worksiteCode, String receivedAt,
			String quantity, String unit, List<Line> inputs, List<Check> checks, boolean canReceive) {

		/** 按服务已核实的当前查询人补充办理权限，原实物回执不持久化此可变字段。 */
		public View forAssignee() {
			return new View(tenantId, factoryCode, workOrderId, workOrderCode, arrangeId, arrangeCode,
					dispatchRequestId, issueActionId, state, actionId, actorId, workerCode, worksiteCode, receivedAt,
					quantity, unit, inputs, checks, true);
		}
	}
}
