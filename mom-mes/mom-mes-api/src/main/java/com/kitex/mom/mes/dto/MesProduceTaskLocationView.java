package com.kitex.mom.mes.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;

import java.util.List;
import java.util.Map;

/**
 * 实际定位回执。页面以该回执确认服务使用了精确条件和原组织。
 *
 * @param tenantId 已核租户 ID 文本
 * @param factoryCode 已核实际工厂
 * @param taskId 已核生产工单 ID 文本，未要求核父工单时可空
 * @param taskCode 已核生产工单编号或来自原工序任务的工单编号，可空
 * @param produceTaskId 已核工序任务 ID 文本，定位整个生产工单时可空
 * @param produceTaskCode 已核工序任务编号，定位整个生产工单时可空
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record MesProduceTaskLocationView(String tenantId, String factoryCode, String taskId, String taskCode,
                                         String produceTaskId, String produceTaskCode) {

	/**
	 * 精确定位分页结果。
	 *
	 * @param records 实际查询的工序任务
	 * @param total 当前筛选的实际总量
	 * @param current 当前页
	 * @param size 每页条数
	 * @param location 本次使用的原单身份
	 */
	public record LocatedPage(List<MesProduceTaskEntity> records, long total, long current, long size,
	                          MesProduceTaskLocationView location) {
	}

	/**
	 * 同一定位范围下各状态的任务条数。
	 *
	 * @param counts 各个实际状态对应的条数
	 * @param location 本次使用的原单身份
	 */
	public record LocatedCounts(Map<String, Long> counts, MesProduceTaskLocationView location) {
	}
}
