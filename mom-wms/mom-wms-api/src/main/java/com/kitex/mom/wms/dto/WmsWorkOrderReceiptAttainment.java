package com.kitex.mom.wms.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * @param tenantId 已核实的实际租户主键文本
 * @param factoryCode 当前账号有权查看的实际工厂
 * @param taskId 查询所用的 MES 原工单主键文本
 * @param observedAt 仓库本次读取快照的 ISO 时刻
 * @param notices 在授权范围内读取的成品原通知；有缺口时不能据此汇总工单净实收
 * @param gap 通知集或原实物账不完整的通用提示；完整时为空
 * @param outsourceReceipts 已授权且核对实际流水的委外末序原件，每轮实收及整份红冲独立保留
 * @param transformReceipts 已授权的转换实收原件及可核定的本工单份额
 */
@Schema(description = "原工单成品入库达成的仓库实收依据")
public record WmsWorkOrderReceiptAttainment(String tenantId, String factoryCode, String taskId, String observedAt,
		List<Notice> notices, String gap, List<OutsourceReceipt> outsourceReceipts, List<TransformReceipt> transformReceipts) {

	/** 旧调用方没有专用交仓原件时仍可创建标准成品对账结果。 */
	public WmsWorkOrderReceiptAttainment(String tenantId, String factoryCode, String taskId, String observedAt,
			List<Notice> notices, String gap) {
		this(tenantId, factoryCode, taskId, observedAt, notices, gap, List.of(), List.of());
	}

	/** 原委外收货投影沿已发布的入参合同构造。 */
	public WmsWorkOrderReceiptAttainment(String tenantId, String factoryCode, String taskId, String observedAt,
			List<Notice> notices, String gap, List<OutsourceReceipt> outsourceReceipts) {
		this(tenantId, factoryCode, taskId, observedAt, notices, gap, outsourceReceipts, List.of());
	}

	/**
	 * @param id WMS 原通知主键文本
	 * @param mesRequestId 原 MES 成品入库申请号；旧来源待核时为空
	 * @param material 原通知产品编码，通知明细未核清时为空
	 * @param unit 原通知产品基本单位，通知明细未核清时为空
	 * @param requested 通知原申请量，按基本单位的十进制文本传输
	 * @param received 已过账的实际收货量，未核清时为空
	 * @param reversed 已执行的实物红冲量，未核清时为空
	 * @param net 实收减红冲，未核清时为空
	 * @param gap 本通知原实物账不能完整核平的原因，完整时为空
	 * @param reversalBasis 本次快照中已核实物红冲的事件摘要，尚无实物红冲或冻结出件缺证时为空
	 */
	@Schema(description = "单张原通知的已过账成品净实收")
	public record Notice(String id, String mesRequestId, String material, String unit, String requested,
			String received, String reversed, String net, String gap, String reversalBasis) {

		/** 沿用只传实际数量的构造方式，红冲事件可由新版查询提供。 */
		public Notice(String id, String mesRequestId, String material, String unit, String requested,
				String received, String reversed, String net, String gap) {
			this(id, mesRequestId, material, unit, requested, received, reversed, net, gap, null);
		}
	}

	/**
	 * @param handoverId 委外末序交仓原单主键文本
	 * @param warehouseCode 已授权且实际过账的原收货仓
	 * @param material 原工单产品编码
	 * @param unit 原产品基本单位
	 * @param received 已过账原实收量，十进制文本
	 * @param reversed 该轮已执行的整份红冲量，未执行为 0
	 * @param receiptBillNo 实收对应的正式成品入库单号
	 * @param receiptFlowId 原过账实收流水主键文本
	 * @param reversalBillNo 已执行的原实物红冲单号，无红冲时为空
	 * @param reversalFlowId 已执行的原实物红冲流水主键文本，无红冲时为空
	 * @param receiptPlanState 正向 PLAN 回写状态，暂不可读取时为空
	 * @param reversalPlanState 红冲 PLAN 回写状态，无红冲或不可读取时为空
	 * @param shares 本轮实收的原正向冻结份额，未冻结、待核或不可读取时为空；整份红冲使各份额净量归零
	 */
	@Schema(description = "委外末序的原实收、红冲和冻结来源计划")
	public record OutsourceReceipt(String handoverId, String warehouseCode, String material, String unit,
			String received, String reversed, String receiptBillNo, String receiptFlowId, String reversalBillNo,
			String reversalFlowId, String receiptPlanState, String reversalPlanState, List<OutsourceShare> shares) {
	}

	/**
	 * @param issueId 来源计划主键文本
	 * @param issueNo 正式来源计划下达号
	 * @param quantity 本轮实际正向收货为原计划冻结的份额，使用原工单基本单位
	 */
	@Schema(description = "委外实际收货的原来源计划正向份额")
	public record OutsourceShare(String issueId, String issueNo, String quantity) {
	}

	/**
	 * 原整收或分收及该工单实际可归属的成品份额。各数量均为原收货产品单位的十进制文本。
	 * @param receiptId 原实收主键，同时定位实际成品入库流水
	 * @param handoverRequest 原 MES 交仓号，可从原仓转换交仓查询
	 * @param warehouseCode 已授权的原实际收货仓
	 * @param receiptBillNo 对应正式成品入库单号
	 * @param reversalBillNo 已核实的正式红冲出库单号，未过账或待核时为空
	 * @param material 转换实际产出物料编码
	 * @param unit 原收货物料单位
	 * @param received 整笔实际过账量，原过账待核时为空
	 * @param reversed 整笔实际已红冲量，过账待核时为空
	 * @param sourceReceived 本工单末序可归属的原实收份额，待核或不适用时为空
	 * @param sourceReversed 本工单末序可归属的原实收红冲份额，待核或不适用时为空
	 * @param attribution ATTRIBUTED 已归属，OTHER_PRODUCT 其他产出物料，UPSTREAM 前序投入，
	 *                    OTHER_SOURCE 本笔属于其他来源，SOURCE_UNVERIFIED 份额待核，POSTING_UNVERIFIED 过账待核
	 */
	@Schema(description = "转换实际收货及原工单末序份额")
	public record TransformReceipt(String receiptId, String handoverRequest, String warehouseCode, String receiptBillNo,
			String reversalBillNo, String material, String unit, String received, String reversed, String sourceReceived,
			String sourceReversed, String attribution) {
	}
}
