package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * 从一笔夹具占用定位原工单上同一内部 SN 的末序逐件报工。
 *
 * @param bindingId 操作员选中的占用实例主键
 * @param tenantId 原租户主键
 * @param factoryCode 实际工厂
 * @param taskId 原工单主键
 * @param taskCode 原工单号
 * @param identifier 绑定时确定的内部单件码
 * @param page 当前页，从一开始
 * @param hasMore 后面是否仍有报工
 * @param reports 原报工，已冲销记录保留供追溯
 */
@Schema(description = "夹具占用对应产品的末序报工")
public record MesBindingFinishedReports(String bindingId, String tenantId, String factoryCode, String taskId,
		String taskCode, String identifier, int page, boolean hasMore, List<Report> reports) {

	/**
	 * @param reportId 原报工主键
	 * @param arrangeCode 报工所属派工号
	 * @param produceTaskCode 原工序任务号
	 * @param status 原报工状态，EFFECTIVE 为有效，REVERSED 为已冲销
	 * @param executionKind 原执行种类，NORMAL 为正常生产，ROUTE_RETURN 为退回重过站
	 */
	public record Report(String reportId, String arrangeCode, String produceTaskCode, String status,
			String executionKind) {}
}
