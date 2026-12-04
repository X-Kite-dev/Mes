package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 现场岗位从原末序报工核对成品入库余额。数量按原报工基本单位，以精确十进制文本传输。
 *
 * @param tenantId 当前租户主键
 * @param factoryCode 已授权的实际工厂
 * @param taskCode 来源工单号
 * @param arrangeCode 来源派工号
 * @param reportId 原报工主键
 * @param unit 报工基本单位
 * @param released 已放行数量，免检时取纠正后有效产出
 * @param occupied 全部原入库申请尚占用的净量，包含已确认红冲或作废的影响
 * @param unallocated 本笔放行量扣除本笔净占用后的余额
 * @param available 工单待入库量按正式顺序分配给本笔的数量，办理受阻时为空
 * @param restriction 当前暂不能申请的业务原因
 */
@Schema(description = "单笔末序报工的入库余额")
public record MesReportInboundBalance(String tenantId, String factoryCode, String taskCode,
		String arrangeCode, String reportId, String unit, String released, String occupied,
		String unallocated, String available, String restriction) {}
