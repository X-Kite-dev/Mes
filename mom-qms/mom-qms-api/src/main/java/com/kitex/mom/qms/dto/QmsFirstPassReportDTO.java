package com.kitex.mom.qms.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.kitex.mom.qms.dto.QmsProductReportedFirstPassDTO.DayView;
import com.kitex.mom.qms.dto.QmsProductReportedFirstPassDTO.UnresolvedRow;
import com.kitex.mom.qms.dto.QmsReportedFirstPassDTO.DimensionGroup;
import com.kitex.mom.qms.dto.QmsReportedFirstPassDTO.Row;
import com.kitex.mom.qms.dto.QmsReportedFirstPassDTO.Totals;

import java.util.List;

/** 期间首判报表的排队、固定快照及分页原件协议。 */
public final class QmsFirstPassReportDTO {

	private QmsFirstPassReportDTO() {
	}

	/**
	 * @param requestId 由客户端为同一次提交保留的标准 UUID，用于恢复未收到的回执
	 * @param productCode 当前工厂精确物料原码
	 * @param processCode 本次采用的实际主工序编码
	 * @param reportedFrom 半开报工期间起点，业务本地整秒
	 * @param reportedTo 半开报工期间终点，业务本地整秒
	 */
	public record RunRequest(String requestId, String productCode, String processCode, String reportedFrom, String reportedTo) {
	}

	/**
	 * @param id 本人提交报表的精确 UUID
	 * @param phase QUEUED、RUNNING、READY 或 FAILED，只有成功时提供固定汇总
	 * @param tenantId 当前实际租户主键文本
	 * @param factoryCode 当前授权工厂
	 * @param productCode 原工单物料编码
	 * @param processCode 工艺冻结主工序
	 * @param reportedFrom 报工本地半开期间起点
	 * @param reportedTo 报工本地半开期间终点
	 * @param observedAt 成功快照的观察时刻，ISO UTC，未计算时为空
	 * @param expiresAt 快照保留到期时刻，ISO UTC
	 * @param message 失败或拒绝原因，可空
	 * @param unresolvedCount 快照中未唯一核对原范围的原件笔数
	 * @param units 同一快照的各原单位汇总，列表入口返回空集合
	 */
	@JsonInclude(JsonInclude.Include.ALWAYS)
	public record RunView(String id, String phase, String tenantId, String factoryCode, String productCode, String processCode,
				String reportedFrom, String reportedTo, String observedAt, String expiresAt, String message, int unresolvedCount,
				List<UnitSummary> units) {
	}

	/**
	 * @param unit 冻结后的原工单计量单位
	 * @param state READY、PARTIAL 或 EMPTY 表示原事实完整度
	 * @param totals 同一冻结单位的全范围统计
	 * @param strictPendingCount 影响严格一次良品率的实物互斥或归属待核笔数
	 * @param trend 按原受理业务日分组的快照汇总
	 * @param groups 按快照的原派工班次、实际产线或两者汇总
	 * @param originalCount 本单位可核原件数，包含正式排除原件
	 */
	@JsonInclude(JsonInclude.Include.ALWAYS)
	public record UnitSummary(String unit, String state, Totals totals, int strictPendingCount, List<DayView> trend,
				List<DimensionGroup> groups, int originalCount) {
	}

	/**
	 * @param orderCode 已确定的原工单编码
	 * @param routeNodeCode 已确定的稳定工程节点编码
	 * @param row 同一快照的原报工及首判依据
	 */
	public record OriginalRow(String orderCode, String routeNodeCode, Row row) {
	}

	/**
	 * @param runId 快照任务 UUID
	 * @param total 同一次筛选下仍可回查的原件总笔数
	 * @param page 从 1 开始的页码
	 * @param size 每页笔数
	 * @param rows 本页原件，分别按 {@link OriginalRow} 或 {@link UnresolvedRow} 返回
	 */
	public record PageView<T>(String runId, int total, int page, int size, List<T> rows) {
	}
}
