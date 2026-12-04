package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * 单笔报工的成品入库申请账，按原分配逐条列出，含已全额释放的申请。
 * @param tenantId 读取时的实际租户主键文本
 * @param factoryCode 实际工厂编码
 * @param taskId 所属工单主键文本
 * @param reportId 原报工主键文本
 * @param unit 原报工的基本单位
 * @param page 当前页码，从一开始
 * @param total 本笔报工在当前组织下的原分配行数
 * @param entries 本页原分配与已确认释放量
 * @param reportMode 原报工或唯一原派工冻结的对象模式，历史归属待核时为空
 */
@Schema(description = "报工成品入库占用明细")
public record MesReportInboundLedger(String tenantId, String factoryCode, String taskId, String reportId,
		String unit, int page, long total, List<Entry> entries, String reportMode) {

	/** 兼容未记录报工模式的历史调用方。 */
	public MesReportInboundLedger(String tenantId, String factoryCode, String taskId, String reportId,
			String unit, int page, long total, List<Entry> entries) {
		this(tenantId, factoryCode, taskId, reportId, unit, page, total, entries, null);
	}

	/**
	 * 当前报工在一次入库申请中的数量，以报工基本单位的十进制文本传输。
	 * @param detailId 原分配行主键文本
	 * @param requestId 可唯一回查的 MES 原申请号
	 * @param fingerprint 原申请指纹，供仓库按冻结来源定位通知
	 * @param allocated 初次申请分配量
	 * @param released MES 已收到红冲回执并实际释放的分配量
	 * @param occupied 当前仍占用的报工量
	 * @param gap 来源不匹配或数量未核平时的原因
	 */
	@Schema(description = "原入库申请与本报工数量")
	public record Entry(String detailId, String requestId, String fingerprint, String allocated,
			String released, String occupied, String gap) {}
}
