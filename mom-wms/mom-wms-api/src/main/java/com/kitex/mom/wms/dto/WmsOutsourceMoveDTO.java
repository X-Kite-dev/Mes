package com.kitex.mom.wms.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/** 仓管岗位从委外原回货办理实物出库的命令、原件清单及实际过账凭证。 */
public final class WmsOutsourceMoveDTO {

	private WmsOutsourceMoveDTO() {
	}

	/**
	 * @param requestId 仓管岗位本次实发的稳定请求号，使用 OUTSOURCE-HANDOVER: 加 UUID
	 * @param warehouseCode 原实收仓库编码
	 * @param orderId 实际外协原申请主键
	 * @param flowId 所选加工品实际入库流水主键
	 * @param quantity 本次实发数量，使用原加工品基本单位及精确小数文本
	 * @param expectedAvailable 操作人核对时的原件库存余额，使用与实发相同的单位和精度
	 * @param scannedCode 现场实物条码，无实物码时按原实际入库单号核对
	 * @param reason 本次实发车间的现场说明
	 * @param evidence 本次实发的现场凭证编号或说明
	 */
	@Schema(description = "委外合格原件仓库实发车间")
	public record Dispatch(String requestId, String warehouseCode, String orderId, String flowId, String quantity,
			String expectedAvailable, String scannedCode, String reason, String evidence) {
	}

	/**
	 * @param flowId 原加工品实际入库流水主键
	 * @param stockId 原实收形成的隔离库存主键
	 * @param billNo 原实际入库单号
	 * @param materialCode 实际受托加工品编码
	 * @param materialName 实际入库的加工品名称
	 * @param unit 加工品基本计量单位
	 * @param originalQuantity 本条实际入库量，使用加工品基本单位
	 * @param available 原件当前可办理的实物余额，使用加工品基本单位
	 * @param batch 原实物批次，可空
	 * @param barcode 原实物条码，可空
	 * @param qualityStatus 待登记、检验中、已判合格、已判不合格或暂无法核定的原件状态
	 * @param qmsTaskId 已实际登记的 QMS 来料检验任务主键，可空
	 * @param serialManaged 原收货是否按单件管理
	 */
	@Schema(description = "原申请下的实际隔离收货及实物余额")
	public record Eligible(String flowId, String stockId, String billNo, String materialCode, String materialName,
			String unit, String originalQuantity, String available, String batch, String barcode, String qualityStatus,
			String qmsTaskId, boolean serialManaged) {
	}

	/**
	 * @param moveId 已过账实物移动主键
	 * @param requestId 仓库实际出库的稳定请求号
	 * @param kind 实发车间 MES_HANDOVER 或原件退供 SUPPLIER_RETURN
	 * @param tenantId 实际租户主键
	 * @param factoryCode 实际原收发工厂编码
	 * @param warehouseCode 实际原收发仓库编码
	 * @param orderId 关联的 WMS 原外协申请主键
	 * @param flowId 原加工品实际入库流水主键
	 * @param stockId 原实际隔离库存主键
	 * @param mesTaskId 冻结来源中的 MES 实际生产工单主键
	 * @param mesOperationId 冻结来源中的 MES 实际工序任务主键
	 * @param operationCode 冻结来源中的 MES 实际工序任务号
	 * @param taskCode 冻结来源中的 MES 实际生产工单号
	 * @param routeNodeCode 冻结委外工序的原路线稳定节点
	 * @param materialCode 实际出库加工品编码
	 * @param materialName 实际出库加工品名称
	 * @param unit 实物加工品基本计量单位
	 * @param quantity 本次实物出库量，使用加工品基本单位及精确小数文本
	 * @param batch 原实物批次，可空
	 * @param barcode 原实物条码，可空
	 * @param serialManaged 原收货是否按单件管理
	 * @param qmsTaskId 对同一原件签发的 QMS 来料检验任务主键
	 * @param outBillId 实际 WMS 出库单主键
	 * @param outBillNo 实际 WMS 出库单号
	 * @param outFlowId 实际 WMS 出库流水主键
	 * @param operator 仓库实际出库操作账号
	 * @param postedAt 实际出库时间，工厂业务时间
	 * @param producedAt 原实物生产日期，可空
	 * @param expiresAt 原实物有效期至，可空
	 */
	@Schema(description = "实际委外加工品出库及原件凭证")
	public record Proof(String moveId, String requestId, String kind, String tenantId, String factoryCode,
			String warehouseCode, String orderId, String flowId, String stockId, String mesTaskId, String mesOperationId,
			String operationCode, String taskCode, String routeNodeCode, String materialCode, String materialName,
			String unit, String quantity, String batch, String barcode, boolean serialManaged, String qmsTaskId,
			String outBillId, String outBillNo, String outFlowId, String operator, String postedAt, String producedAt,
			String expiresAt) {
	}
}
