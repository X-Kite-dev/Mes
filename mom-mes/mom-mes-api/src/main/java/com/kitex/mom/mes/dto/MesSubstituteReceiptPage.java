package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * 按一项已批准的 MRP 替代分配读取 WMS 账面数量和 MES 原签收。所有数量和主键按原文传输。
 * @param mrpId 原需求行主键
 * @param tenantId 当前授权租户
 * @param factoryCode 当前授权工厂
 * @param reservationNo PLAN 与 WMS 相互对应的替代预留号
 * @param requirement 原需求物料
 * @param actual 批准分配的实际替代料
 * @param ratio WMS 预留时每一需求单位对应的实物量
 * @param issued WMS 预留账已出库量，按替代料单位
 * @param returned WMS 预留账已退回量，按替代料单位
 * @param lines 原出库明细对应的收料通知及逐笔签收，尚未签收的通知也保留
 * @param more 是否还有下一页
 */
@Schema(description = "替代料批准分配后的发料与线边签收")
public record MesSubstituteReceiptPage(String mrpId, String tenantId, String factoryCode, String reservationNo,
		String requirement, String actual, String ratio, String issued, String returned, List<Line> lines, boolean more) {

	/**
	 * @param noticeId MES 收料通知主键
	 * @param wmsDetailId WMS 原出库明细主键，历史缺失可空
	 * @param outBill 原发料来源单号
	 * @param pickingBill 生产领料单号
	 * @param batch 出库实物批次
	 * @param unit 实物计量单位
	 * @param ratio 本通知记录的替代比例
	 * @param notified 本通知量，分次签收时同一通知重复展示
	 * @param netReceived 本通知的当前净签收量
	 * @param receiptId 原签收主键，尚无逐笔签收时为空
	 * @param received 本笔原签收量
	 * @param reversed 本笔签收是否已有冲销原件
	 */
	public record Line(String noticeId, String wmsDetailId, String outBill, String pickingBill, String batch,
			String unit, String ratio, String notified, String netReceived, String receiptId, String received,
			boolean reversed) {
	}
}
