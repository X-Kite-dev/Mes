package com.kitex.mom.wms.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** MES 冻结工序与 WMS 正式外协实物账的按原单合同。数量和大主键使用精确文本。 */
public final class WmsMesOutsourceDTO {

	private WmsMesOutsourceDTO() {
	}

	/**
	 * @param tenantId 实际租户
	 * @param factoryCode 实际工厂
	 * @param operationId MES 已下达工序任务主键
	 * @param taskId 实际生产工单主键
	 * @param operationCode MES 实际工序任务号
	 * @param taskCode 实际生产工单号
	 * @param routeNodeCode 原路线稳定节点
	 * @param apsOperationId 下达时的原 APS 委外工序主键
	 * @param materialCode 原工单产品
	 * @param materialName 原工单产品名称
	 * @param unit 正式发起时核定的原产品基本单位，历史显示取冻结的仓库计划
	 * @param quantity 原工序下达量，单位为原产品基本单位
	 * @param reference 仓库必须引用的正式来源号
	 */
	public record Source(String tenantId, String factoryCode, String operationId, String taskId, String operationCode,
			String taskCode, String routeNodeCode, String apsOperationId, String materialCode, String materialName,
			String unit, String quantity, String reference) {
	}

	/**
	 * @param status WMS 实际读取状态，FOUND、NOT_REGISTERED、NOT_INSTALLED 或 FORBIDDEN
	 * @param orders 现行及已终止的原外协申请
	 */
	public record Reconciliation(String status, List<Order> orders) {
	}

	/**
	 * @param status MES 委外台账读取状态，区分未建单、不可读取、历史及非委外工序
	 * @param message 需要操作员处理的实际状态说明
	 * @param source 原 MES 工序依据，可为空
	 * @param orders 验证通过的 WMS 原申请及守恒凭证
	 */
	public record Board(String status, String message, Source source, List<Order> orders) {
	}

	/**
	 * @param orderId WMS 原外协申请主键
	 * @param warehouseCode 实际收发仓库
	 * @param partyCode 原加工方编码
	 * @param state 原申请实际状态
	 * @param reference MES 生成的原工序来源号
	 * @param plannedOutput 冻结加工品交付量
	 * @param received 累计加工品实收量
	 * @param outputReturned 累计加工品按原件退回量
	 * @param netOutput 累计加工品净实收量
	 * @param declaredShortfall 原关单明确声明的短交量
	 * @param pendingOutput 原交付计划中尚未实收或处置数量
	 * @param closureReference 独立对账关闭时的原凭证，可空
	 * @param issues 逐原发出流水的原物料在外账
	 * @param deliveries 逐原收货流水的加工品实收和退回
	 * @param outputUnit WMS 正式外协申请冻结的加工品基本单位
	 */
	public record Order(String orderId, String warehouseCode, String partyCode, String state, String reference,
			String plannedOutput, String received, String outputReturned, String netOutput, String declaredShortfall,
			String pendingOutput, String closureReference, List<Issue> issues, List<Delivery> deliveries, String outputUnit) {
	}

	/**
	 * @param flowId 原发出流水主键
	 * @param billNo 原正式出库单号
	 * @param materialCode 原发出物料
	 * @param unit 原物料基本单位
	 * @param issued 原发出量
	 * @param returned 沿该原件收回量
	 * @param accounted 关单时针对该原件声明的耗用或处置量
	 * @param atSupplier 仍在加工方且尚未收回或处置的量
	 */
	public record Issue(String flowId, String billNo, String materialCode, String unit, String issued, String returned,
			String accounted, String atSupplier) {
	}

	/**
	 * @param tenantId 实际接收租户
	 * @param factoryCode 实际收货工厂
	 * @param warehouseCode 原实收仓库
	 * @param orderId 实际 WMS 外协申请主键
	 * @param operationId 登记本次实际回货的原 WMS RECEIVE_OUTPUT 办理主键
	 * @param flowId 原加工品入库流水主键，质检登记的唯一来源
	 * @param stockId 原流水入账形成的隔离库存主键
	 * @param billId 原正式入库单主键
	 * @param billNo 原正式入库单号
	 * @param billDetailId 与原流水匹配的实际入库明细主键
	 * @param materialCode 原冻结加工品编码
	 * @param materialName 实收时的加工品名称
	 * @param unit 原加工品基本单位
	 * @param quantity 该流水按原加工品基本单位实际入账的数量
	 * @param batch 实物批次，可空
	 * @param barcode 实物条码，可空
	 * @param serialManaged 是否原单件实物
	 * @param supplierCode 原申请冻结的实际加工方编码
	 * @param producedAt 入库实物生产日期，ISO 日期文本，可空
	 */
	@Schema(description = "委外加工品实际隔离收货的原件与计量依据")
	public record InspectionSource(String tenantId, String factoryCode, String warehouseCode, String orderId,
			String operationId, String flowId, String stockId, String billId, String billNo, String billDetailId,
			String materialCode, String materialName, String unit, String quantity, String batch, String barcode,
			boolean serialManaged, String supplierCode, String producedAt) {
	}

	/**
	 * @param status 历史实收 LEGACY、已隔离待登记 WAITING_INSPECTION、检验中 INSPECTING、
	 *               QMS 已判合格 QUALIFIED、已判不合格 REJECTED 或暂无法核定 UNAVAILABLE
	 * @param taskId 实际 QMS 来料质检任务主键，可空
	 * @param decidedAt QMS 终判时间，工厂业务时间，可空
	 */
	@Schema(description = "原实收加工品的实际检验状态")
	public record InspectionProgress(String status, String taskId, String decidedAt) {
	}

	/**
	 * @param flowId 原加工品正式实收流水
	 * @param billNo 实收单号
	 * @param stockId 首次实际入库的库存主键
	 * @param barcode 收货实物码，可空
	 * @param batch 收货实际批次，可空
	 * @param materialCode 收货加工品
	 * @param unit 原加工品基本单位
	 * @param received 原件实际收货量
	 * @param returned 沿该原入库退还加工方的量
	 * @param net 原实收扣减已退还后的净量
	 * @param inspection 对应该笔回货实物的质检状态，只用于回读
	 */
	public record Delivery(String flowId, String billNo, String stockId, String barcode, String batch, String materialCode,
			String unit, String received, String returned, String net, InspectionProgress inspection) {

		/** 保留已验真的原物流数量和标识，附上当前质量回执。 */
		public Delivery withInspection(InspectionProgress progress) {
			return new Delivery(flowId, billNo, stockId, barcode, batch, materialCode, unit, received, returned, net, progress);
		}
	}
}
