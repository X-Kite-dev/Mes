package com.kitex.mom.wms.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 一次已执行的仓库成品红冲及其 MES 确认结果。
 *
 * @param state 投递状态 PENDING、SENDING、RETRY、DEAD、DELIVERED，原件不一致时为 UNVERIFIED
 * @param eventId 本张红冲单的永久投递号，原件待核时为空
 * @param mesReceiptId 已确认的 MES 原入库回执主键文本
 * @param quantity MES 确认的本次整张红冲数量，按通知基本单位返回十进制文本
 * @param acceptedAt MES 确认时间，未确认时为空
 */
@Schema(description = "成品红冲的工单回写结果")
public record WmsFinishedGoodsMesWriteback(String state, String eventId, String mesReceiptId,
		String quantity, String acceptedAt) {

	/** 无法将消息或确认原件与本工单、通知及数量核平。 */
	public static WmsFinishedGoodsMesWriteback unverified() {
		return new WmsFinishedGoodsMesWriteback("UNVERIFIED", null, null, null, null);
	}
}
