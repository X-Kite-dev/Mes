package com.kitex.mom.mes.dto;

import java.util.List;

/**
 * 从选定 QMS 处置回执追到实际 MES 库存转换，按转换凭证号翻页。
 * @param tenantId 当前租户主键文本
 * @param factoryCode 当前获授权工厂
 * @param actorId 查阅人员主键文本
 * @param inspectionId 原工序检验任务主键文本
 * @param eventId 所选处置事件号
 * @param receiptId 所选处置回执号
 * @param quantity 该次处置批准数量，按送检任务单位计数
 * @param appliedEventId 实际转换库存的 MES 事件号，未核定时为空
 * @param groupQuantity 同批实际转换的合计，十进制文本
 * @param reason 不能认定该次处置库存份额的业务原因，已核清时为空
 * @param items 本页原件及归属范围，各行上限不能相加作为可退数量
 * @param hasMore 是否可按本页末行凭证号继续查询
 */
public record MesDispositionStockPage(String tenantId, String factoryCode, String actorId, String inspectionId,
		String eventId, String receiptId, int quantity, String appliedEventId, String groupQuantity, String reason,
		List<Item> items, boolean hasMore) {

	/**
	 * @param proofId 库存转换原凭证号
	 * @param reportId 原生产报工号
	 * @param stockId 转换后库存主键文本
	 * @param converted 该凭证实际放行数量
	 * @param minimum 所选处置可确定属于这笔库存的最小数量
	 * @param maximum 所选处置可能属于这笔库存的最大数量，与最小值相等即已精确归属
	 * @param unit 转换时原库存单位
	 * @param remainingMinimum 扣除该处置在本凭证历次退回后的可证明份额，不含实时占用核查
	 */
	public record Item(String proofId, String reportId, String stockId, String converted,
			String minimum, String maximum, String unit, String remainingMinimum) {
		/** 兼容历史查询样板；未核已退数量时只能查看原份额。 */
		public Item(String proofId, String reportId, String stockId, String converted, String minimum, String maximum, String unit) {
			this(proofId, reportId, stockId, converted, minimum, maximum, unit, null);
		}
	}
}
