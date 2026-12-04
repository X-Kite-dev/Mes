package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;

/** WMS 已作废且从未登记收货的整张成品通知。按仓库原通知和 MES 原申请永久识别。 */
public record MesUnreceivedNoticeVoid(
		@Schema(description = "仓库作废原通知主键") Long noticeId,
		@Schema(description = "原通知租户") Long tenantId,
		@Schema(description = "原通知工厂编码") String factoryCode,
		@Schema(description = "来源生产工单主键") Long taskId,
		@Schema(description = "原收货仓库编码") String warehouseCode,
		@Schema(description = "MES 入库申请原号") String requestId,
		@Schema(description = "MES 原申请 SHA-256 指纹") String fingerprint,
		@Schema(description = "作废整单数量，单位同原报工") BigDecimal quantity) {

	/** JSON 数量的尾零不参与同一通知的身份判断。 */
	public MesUnreceivedNoticeVoid {
		if (quantity != null) {
			quantity = quantity.stripTrailingZeros();
		}
	}

	/** 已释放报工占用且全部来源计划已确认。原命令重投返回同一 MES 回执主键。 */
	public record Receipt(
			@Schema(description = "WMS 冻结的原作废通知") MesUnreceivedNoticeVoid original,
			@Schema(description = "MES 原入库申请永久回执主键") Long receiptId) {
	}
}
