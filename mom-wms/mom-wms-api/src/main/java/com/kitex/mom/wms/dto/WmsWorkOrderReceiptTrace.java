package com.kitex.mom.wms.dto;

import java.util.List;
import java.util.Map;

/**
 * 当前工厂和授权收货仓内，一张 MES 工单的成品收货原件。一次展开一张通知。
 *
 * @param tenantId 已核实名用户的租户主键文本
 * @param factoryCode 实际工厂编码
 * @param taskId 源 MES 工单主键文本
 * @param noticeCount 可见的成品入库通知数
 * @param notice 当前通知及对账结果，无可见记录时为空
 * @param bills 当前通知下的实际入库单，含未审核单
 * @param movementCount 当前通知在授权仓范围内的实收及红冲流水行数
 * @param movements 当前页流水，按流水主键稳定排序
 * @param mesWritebacks 本页有权查看的红冲单号及其 MES 回写结果，多条流水共用一次回执
 * @param barcodeReceipt 所选实物条码在整张通知中的仓库实录数量，未指定条码时为空
 * @param containerReceipt 指定收货容器在本通知内的全量实收核对，未指定容器时为空
 */
public record WmsWorkOrderReceiptTrace(String tenantId, String factoryCode, String taskId, long noticeCount,
		Notice notice, List<Bill> bills, long movementCount, List<Movement> movements,
		Map<String, WmsFinishedGoodsMesWriteback> mesWritebacks, ContainerReceipt containerReceipt,
		BarcodeReceipt barcodeReceipt) {

	/**
	 * @param code 本次从生产箱单选取的完整容器码
	 * @param received 该容器原始已过账数量，单位同通知
	 * @param reversed 引用这些原入库流水的累计红冲数量，按收货时的原容器归集
	 * @param net 已过账减红冲的本容器净实收，原始归属不全时为空
	 * @param gap 无法核清数量或收货容器的原因，核平时为空
	 */
	public record ContainerReceipt(String code, String received, String reversed, String net, String gap) {
	}

	/**
	 * @param code 所选实物的完整条码，与库存流水上的原始条码精确匹配
	 * @param received 仓库按该条码实录的已过账数量，单位同通知
	 * @param reversed 已核对原入库流水和实物的同码红冲数量
	 * @param net 同码实收减同码红冲，原件缺失时为空
	 * @param gap 通知未核平或部分已过账实物未登记条码时的原因
	 */
	public record BarcodeReceipt(String code, String received, String reversed, String net, String gap) {
	}

	/**
	 * @param id WMS 原通知主键文本
	 * @param warehouseCode 收货仓编码
	 * @param mesRequestId 去除 WMS 命名空间的原 MES 入库申请号，历史来源缺失时为空
	 * @param state 通知状态，0 待处理、1 处理中、2 已完成、3 已作废
	 * @param material 工单产品编码，通知明细未唯一确认时为空
	 * @param unit 通知明细的产品基本单位，未唯一确认时为空
	 * @param requested 通知申请量，十进制文本
	 * @param received 经原单及正向库存流水核实的累计实收量，按基本单位，待核时为空
	 * @param unreceived 原通知申请量减正向累计实收量，红冲不重开原通知，凭据未核平时为空
	 * @param reversed 已与反向流水核平的累计红冲量，来源待核时为空
	 * @param net 实收减已执行红冲后的净实收量，仅完整核平时返回
	 * @param gap 数量、单位或原始凭据待核的原因，核平时为空
	 * @param reportSources 本张通知申请量的 MES 报工组成，独立于各次实收和红冲
	 * @param registered 原通知累计已登记量，含未过账入库单，按基本单位
	 * @param awaitingPosting 已登记且尚未过账的基本单位数量，来源待核时为空
	 * @param unregistered 申请中尚未登记到入库单的基本单位数量，来源待核时为空
	 */
	public record Notice(String id, String warehouseCode, String mesRequestId, String state, String material,
			String unit, String requested, String received, String unreceived, String reversed, String net, String gap,
			ReportSources reportSources, String registered, String awaitingPosting, String unregistered) {
	}

	/**
	 * @param reports 原通知中逐笔冻结的报工分配，来源待核时为空列表
	 * @param gap 无法核对分配的原因，已核平时为空
	 */
	public record ReportSources(List<ReportAllocation> reports, String gap) {
	}

	/**
	 * @param reportId MES 原报工主键文本
	 * @param allocated 此报工用于当前通知的申请量，按通知基本单位
	 * @param qualityState 申请时的数量状态，NOT_REQUIRED 免检、PARTIAL 部分放行、RELEASED 全部放行
	 * @param qualityTaskIds 该笔报工在申请时引用的质检任务主键文本，可为空列表
	 * @param netReceipt 本通知中该报工净实收量的上下界，库存流水未核平或仅读取申请时为空
	 */
	public record ReportAllocation(String reportId, String allocated, String qualityState, List<String> qualityTaskIds,
			QuantityRange netReceipt) {

		/** 只提供原申请分配的调用方可以继续沿用旧构造方式，净实收留待库存流水核验。 */
		public ReportAllocation(String reportId, String allocated, String qualityState, List<String> qualityTaskIds) {
			this(reportId, allocated, qualityState, qualityTaskIds, null);
		}
	}

	/**
	 * 根据本通知的分配量和净实收量得出的范围，单位与通知一致。两端相等时数量唯一。
	 * @param lower 至少可归属该报工的数量，十进制文本
	 * @param upper 至多可归属该报工的数量，十进制文本
	 */
	public record QuantityRange(String lower, String upper) {
	}

	/**
	 * @param id 入库单主键文本
	 * @param number 入库单号
	 * @param state 原入库单状态，含 Web 审核与 PDA 完成状态
	 * @param quantity 本单已登记的基本单位数量，逐行核对原通知明细后返回
	 */
	public record Bill(String id, String number, String state, String quantity) {
	}

	/**
	 * @param id 库存流水主键文本
	 * @param billNo 原入库单号
	 * @param direction 入库 in 或红冲 out
	 * @param correctionNo 已执行的原红冲单号，入库或无法核实时为空
	 * @param originalFlowId 红冲指向的原实收流水主键文本
	 * @param material 该笔流水的物料编码
	 * @param unit 该笔流水的基本单位
	 * @param quantity 流水数量的十进制文本，方向独立展示
	 * @param batch 实收批次，按实际记录可空
	 * @param barcode 实收单件标识，数量模式可空
	 * @param warehouse 实际登账仓编码，成品转仓后红冲可与原收货仓不同
	 * @param site 登账库位编码
	 * @param verified 本行已核实原申请、通知明细、入库单及流水关系
	 * @param receiptContainerCode 原入库单明细与正向库存流水共同确认的容器，历史缺证时为空
	 */
	public record Movement(String id, String billNo, String direction, String correctionNo, String originalFlowId,
			String material, String unit, String quantity, String batch, String barcode, String warehouse,
			String site, boolean verified, String receiptContainerCode) {
	}
}
