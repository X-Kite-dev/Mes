package com.kitex.mom.qms.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.kitex.mom.qms.dto.QmsReportedFirstPassDTO.DimensionGroup;
import com.kitex.mom.qms.dto.QmsReportedFirstPassDTO.Row;
import com.kitex.mom.qms.dto.QmsReportedFirstPassDTO.Totals;

import java.util.List;

/** 同工厂、同物料、同工序的原报工首判及原单下钻。 */
public final class QmsProductReportedFirstPassDTO {

	private QmsProductReportedFirstPassDTO() {
	}

	/**
	 * @param tenantId 当前实际租户主键文本
	 * @param factoryCode 当前已授权的实际工厂
	 * @param productCode 原工单产品编码
	 * @param processCode 工单工艺冻结的主工序编码
	 * @param reportedFrom 半开报工窗口起点，按工厂业务本地时间
	 * @param reportedTo 半开报工窗口终点，按工厂业务本地时间
	 * @param observedAt 本次原单读取的服务端 UTC 时刻
	 * @param unresolvedCount 尚不能确认工单、工序、时间或单位的原单笔数
	 * @param units 各工单冻结单位的独立统计，空范围返回空集合
	 * @param unresolvedRows 尚不能归入某一工单工序总体的原报工或不良明细
	 */
	@JsonInclude(JsonInclude.Include.ALWAYS)
	public record ProductView(String tenantId, String factoryCode, String productCode, String processCode,
				String reportedFrom, String reportedTo, String observedAt, int unresolvedCount, List<UnitView> units,
				List<UnresolvedRow> unresolvedRows) {
	}

	/**
	 * @param unit 原工程冻结的计量单位，不换算不同单位
	 * @param state READY、PARTIAL 或 EMPTY，沿原报工首判状态
	 * @param totals 该单位汇总，无法确认的分母及比例保留为空
	 * @param strictPendingCount 可能影响该单位总体的范围归属或实物互斥待核笔数
	 * @param trend 该单位按本地报工受理日的汇总
	 * @param orders 同一次读取得到的工单节点原件及其首判状态
	 * @param groups 该单位同一总体的派工班次、产线及组合汇总
	 */
	@JsonInclude(JsonInclude.Include.ALWAYS)
	public record UnitView(String unit, String state, Totals totals, int strictPendingCount, List<DayView> trend,
				List<OrderNodeView> orders, List<DimensionGroup> groups) {
	}

	/**
	 * @param day 原报工受理时刻所属的本地自然日，格式为 yyyy-MM-dd
	 * @param state READY、PARTIAL 或 EMPTY，沿原报工首判状态
	 * @param totals 同一原单位和受理日下的汇总
	 * @param rowCount 该日已归属的原报工明细笔数，包含正式排除行
	 * @param strictPendingCount 可能影响该日总体的范围归属或实物互斥待核笔数
	 */
	@JsonInclude(JsonInclude.Include.ALWAYS)
	public record DayView(String day, String state, Totals totals, int rowCount, int strictPendingCount) {
	}

	/**
	 * @param orderCode 原生产工单编码
	 * @param routeNodeCode 该工单的稳定工艺节点，允许同一主工序对应不同节点
	 * @param state 工单节点自身范围的首判状态
	 * @param totals 工单节点自身范围的数量及首判指标
	 * @param rows 工单节点的原报工及正式首判证据
	 */
	@JsonInclude(JsonInclude.Include.ALWAYS)
	public record OrderNodeView(String orderCode, String routeNodeCode, String state, Totals totals, List<Row> rows) {
	}

	/**
	 * @param sourceKind REPORT 为原正常报工，NG 为原直接生产不良
	 * @param reportId 原报工主键文本，须和来源类型共同使用
	 * @param orderCode 原报工保存的工单编码，旧报工未留存时为空
	 * @param operationCode 原报工保存的工序任务编码，旧报工未留存时为空
	 * @param reportedAt 可知的原报工本地时刻，无可采用时刻时为空
	 * @param reason 本笔原单范围、单位、工艺或受理时间待核的依据
	 */
	@JsonInclude(JsonInclude.Include.ALWAYS)
	public record UnresolvedRow(String sourceKind, String reportId, String orderCode, String operationCode, String reportedAt,
				String reason) {
	}
}
