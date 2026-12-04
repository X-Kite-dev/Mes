package com.kitex.mom.mes.dto;

/**
 * 已应用事件实际写入的一笔质量库存转换。
 * @param id 库存转换凭证号
 * @param reportId 来源生产报工号
 * @param sourceStockId 转换前库存行
 * @param resultStockId 转换后库存行，部分数量转换可拆成新行
 * @param status 转换后的质量状态 RELEASED 或 REJECTED
 * @param quantity 本次实际转换数量的十进制文本
 * @param unit 原库存单位，历史缺失可空
 */
public record MesInspectionStockEffect(String id, String reportId, String sourceStockId, String resultStockId,
		String status, String quantity, String unit) {
}
