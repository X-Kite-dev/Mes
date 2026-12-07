package com.kitex.mom.mes.dto;

/** 工序检验逐件返工的生产来源。QMS 提供原任务身份，MES 逐项核对接单原文后返回一件的计划归属。 */
public final class MesReworkPieceSource {

	private MesReworkPieceSource() {
	}

	/**
	 * @param inspectionId QMS 原工序检验任务主键
	 * @param tenantId 已授权的实际租户
	 * @param factoryCode 原任务工厂
	 * @param requestId 取得 QMS 回执的 MES 报检请求
	 * @param requestFingerprint 原报检请求摘要
	 * @param taskCode 原生产工单号
	 * @param operationCode 实际工序任务号
	 * @param phase 检验阶段
	 * @param materialCode 受检物料
	 * @param processCode 原工序编码
	 * @param standardId 原检验标准主键
	 * @param batchNo 原生产批号，可空
	 * @param orderId 原报检记录的工单主键文本，可空
	 * @param quantity 当前送检批件数
	 * @param delFlag QMS 原任务删除标记，只有有效任务可取证
	 * @param identifier QMS 原样本采集的实物标识
	 */
	public record Query(Long inspectionId, Long tenantId, String factoryCode, String requestId,
			String requestFingerprint, String taskCode, String operationCode, String phase, String materialCode,
			String processCode, Long standardId, String batchNo, String orderId, Integer quantity, String delFlag,
			String identifier) {
	}

	/**
	 * @param inspectionId 原检验任务主键文本
	 * @param tenantId 实际租户主键文本
	 * @param factoryCode 实际工厂
	 * @param requestId 两域共同确认的报检请求
	 * @param taskCode 原生产工单
	 * @param operationCode 原工序任务
	 * @param identifier 质检登记的原始标识
	 * @param canonicalIdentifier 原报工与成功过站共同确认的规范码
	 * @param reportId 有效单件报工主键文本
	 * @param passId 原成功过站主键文本
	 * @param unit 单件报工基本单位
	 * @param issueNo 唯一来源计划号，份额为一个基本单位
	 * @param allocationId APS 冻结来源行，普通直接计划可空
	 * @param assignmentId 显式来源核定版本，直接归属可空
	 */
	public record Proof(String inspectionId, String tenantId, String factoryCode, String requestId,
			String taskCode, String operationCode, String identifier, String canonicalIdentifier, String reportId,
			String passId, String unit, String issueNo, String allocationId, String assignmentId) {
	}

	/**
	 * @param origin 质检原任务和已登记的样本标识
	 * @param eventId 原任务当前正式判定事件
	 * @param eventFingerprint 该事件在两域使用的同一摘要
	 */
	public record StockQuery(Query origin, Long eventId, String eventFingerprint) {
	}

	/**
	 * @param id 原报工仍在库的一整件库存行主键文本
	 * @param warehouseCode 线边仓库编码，可空
	 * @param siteCode 库存工位编码，可空
	 */
	public record Stock(String id, String warehouseCode, String siteCode) {
	}

	/**
	 * @param source 本次库存核对时重新查证的报工、过站与计划
	 * @param stock 该件当前带质量锁的待判库存
	 */
	public record Handover(Proof source, Stock stock) {
	}
}
