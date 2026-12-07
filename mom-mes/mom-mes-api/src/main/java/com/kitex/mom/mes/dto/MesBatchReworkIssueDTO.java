package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 批返工受控下达的请求和原件回执，数量沿原质检批准的实物口径。 */
public final class MesBatchReworkIssueDTO {

	private MesBatchReworkIssueDTO() {
	}

	/** 批返工方案、实物及工单下达的当前确认状态。 */
	public enum State {
		/** 尚未接收实物或原实物已退回。 */
		WAIT_INPUT,
		/** 当前接收尚无适用的已批准执行方案。 */
		WAIT_PLAN,
		/** 当前实物和方案可提交下达。 */
		READY,
		/** 已在事务中占用原件，实际工单和工序尚未提交，仅供内部使用。 */
		PREPARED,
		/** 正式工单和实际待派工工序已提交，原判退实物仍保持隔离。 */
		ISSUED
	}

	/**
	 * 按同一原动作号下达并占用已批准的判退实物。
	 * @param actionId 下达原动作 UUID，重试保持不变
	 * @param inputActionId 当前实际接收动作 UUID
	 * @param planId 与当前接收关联的已批准方案主键文本
	 */
	@Schema(description = "批返工工单原号下达命令")
	public record Command(String actionId, String inputActionId, String planId) {
	}

	/**
	 * 返回当前资格或已实际提交的同一 MES 下达回执。
	 * @param tenantId 当前已核实的租户主键文本
	 * @param factoryCode 当前已核实的实际工厂编码
	 * @param workOrderId 批返工工单主键文本
	 * @param workOrderCode 批返工工单原编号
	 * @param requestId QMS 原批返工建单请求号
	 * @param state 工单下达资格或已提交状态
	 * @param inputActionId 当前实际工单接收原号，尚未接收时为空
	 * @param planId 适用的已批准执行方案主键文本，待方案批准时为空
	 * @param actionId 下达原动作 UUID，未下达时为空
	 * @param actorId 实际下达经办人主键文本，未下达时为空
	 * @param issuedAt 实际下达业务时间，未下达时为空
	 * @param operationId 已生成的实际返工工序任务主键文本，未下达时为空
	 * @param operationCode 已生成的实际返工工序任务编号，未下达时为空
	 * @param quantity 原工单已批准的实物数量文本
	 * @param unit 原判退实物计量单位
	 * @param inputs 原申请的判退实物，供核对占用范围
	 */
	@Schema(description = "批返工实际下达与原件占用回执")
	public record View(String tenantId, String factoryCode, String workOrderId, String workOrderCode, String requestId,
			State state, String inputActionId, String planId, String actionId, String actorId, String issuedAt,
			String operationId, String operationCode, String quantity, String unit, List<MesBatchReworkInputDTO.Line> inputs) {
	}
}
