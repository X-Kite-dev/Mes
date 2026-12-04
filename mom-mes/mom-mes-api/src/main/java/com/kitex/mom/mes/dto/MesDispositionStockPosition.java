package com.kitex.mom.mes.dto;

/**
 * 一次处置退回核对时读取的当前实物与报工占用，同笔报工多个库存行共用报工级占用。
 * @param tenantId 真实租户主键文本
 * @param factoryCode 当前获授权工厂
 * @param actorId 当前查阅人员主键文本
 * @param inspectionId 原工序检验任务主键文本
 * @param eventId 所选原处置事件主键文本
 * @param receiptId 所选的原放行回执号
 * @param proofId 本次定位的转换凭证号
 * @param reportId 原报工号
 * @param stockId 转换后库存号
 * @param stockQuantity 原库存行的当前实存量，来源或单位不符时为空
 * @param stockStatus 当前检验状态
 * @param inventoryLocked 当前行是否已锁定，历史状态未知时为空
 * @param reportReleased 该报工当前质量放行量，单位与原凭证相同
 * @param inbound 该报工仍占成品入库申请的净量，发仓结果未知时为空
 * @param inboundGap 入库分配未能核清的原因
 * @param packaging 该报工的封箱、待封、拆出数量和箱号；无包装业务时为空
 * @param packagingGap 缺少包装模式、原派工或报工单位等无法核对的原因
 * @param wipTransfers 该报工未关闭或有核销损失的在制转运记录数
 * @param unit 原库存转换的计量单位
 */
public record MesDispositionStockPosition(String tenantId, String factoryCode, String actorId, String inspectionId,
		String eventId, String receiptId,
		String proofId, String reportId, String stockId, String stockQuantity, String stockStatus,
		Boolean inventoryLocked, String reportReleased, String inbound, String inboundGap,
		MesReportReverseRequestDTO.PackingBalance packaging, String packagingGap, long wipTransfers, String unit) {
}
