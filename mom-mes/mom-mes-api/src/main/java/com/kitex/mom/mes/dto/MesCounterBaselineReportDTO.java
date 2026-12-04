package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * @param tenantId 原交接单的租户主键文本
 * @param factoryCode 原交接所在工厂
 * @param ruleId 批准时的累计计数规则主键文本
 * @param caseId 已批准交接单主键文本
 * @param arrangeCode 交接时指定的目标派工
 * @param boundaryEvent 建立边界的设备来源事件号
 * @param boundaryValue 边界原始累计读数，单位为设备计数单位
 * @param superseded 该规则是否已有下一张已批准的交接单
 * @param takeovers 本规则在该派工上两次交接之间的接管报工，按原登记单位分别合计
 * @param previousReport 有接管记录且上次交接期间可核实的末笔设备报工；无可核实原件时为空
 * @param report 本次交接生效期间产生的第一笔原报工，期间未报工时为空
 */
@Schema(description = "设备累计计数交接及首笔实际报工")
public record MesCounterBaselineReportDTO(String tenantId, String factoryCode, String ruleId,
		String caseId, String arrangeCode, String boundaryEvent, String boundaryValue,
		boolean superseded, Receipt report, List<Takeover> takeovers, Receipt previousReport) {

	/**
	 * @param unit 原报工单位，历史缺失时为空
	 * @param reportCount 该单位下的接管报工笔数
	 * @param originalQuantity 接管时的原登记数量合计；任一数量或单位缺失时为空
	 * @param lastReportId 该单位下最后一笔接管报工的主键文本
	 */
	@Schema(description = "交接前本派工的人工或 API 接管产出")
	public record Takeover(String unit, String reportCount, String originalQuantity, String lastReportId) {
	}

	/**
	 * @param id 原报工主键文本，完整冲销后仍指向原件
	 * @param taskCode 报工归属的生产工单
	 * @param sourceEvent 首笔报工的设备来源事件号
	 * @param eventTime 设备采集时间
	 * @param reading 首笔报工时的累计读数，单位同边界读数
	 * @param originalQuantity 按当时倍率折算的原报工数，以报工单位计
	 * @param effectiveQuantity 扣除纠正后的当前有效报工数，历史缺值时为空
	 * @param unit 原报工单位，历史可空
	 * @param status 原报工状态，EFFECTIVE 为有效，REVERSED 为已冲销
	 * @param quality 原报工最近一次质量数量回写，以原报工单位计
	 * @param finalOperation 原派工是否末序，历史派工不唯一或缺失时为空
	 */
	@Schema(description = "原设备事件和报工数量回执")
	public record Receipt(String id, String taskCode, String sourceEvent, String eventTime,
			String reading, String originalQuantity, String effectiveQuantity, String unit, String status,
			Quality quality, Boolean finalOperation) {
	}

	/**
	 * @param status 本笔质量数量状态，例如待判、部分判定、放行或无需检验
	 * @param released MES 已确认放行的数量，未记录时为空
	 * @param pending 尚待判定的数量，未记录时为空
	 * @param rejected 已判拒绝的数量，未记录时为空
	 */
	@Schema(description = "本笔设备报工的质量数量")
	public record Quality(String status, String released, String pending, String rejected) {
	}
}
