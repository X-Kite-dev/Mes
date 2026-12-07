package com.kitex.mom.qms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** 只读核末序原报工的 MES 线边库记账，所有原件连接显式核实际组织。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface QmsTerminalQualityTransferMapper {

	/** @return 原证据表未安装返回空；已安装时返回当前数据库账号是否可读取。 */
	@Select("""
			WITH sources AS (
			    SELECT n.oid AS schema_id, c.oid AS relation
			    FROM (VALUES ('mes_task_report'), ('mes_production_output_birth'),
			        ('mes_production_good_stock_birth'), ('mes_production_good_flow_birth'),
			        ('mes_warehouse_inout')) AS required(name)
			    LEFT JOIN pg_catalog.pg_namespace n ON n.nspname = 'mom_mes'
			    LEFT JOIN pg_catalog.pg_class c ON (c.relnamespace, c.relname) = (n.oid, required.name)
			     AND c.relkind IN ('r', 'p')
			)
			SELECT CASE WHEN count(relation) <> count(*) THEN NULL
			    ELSE bool_and(has_schema_privilege(schema_id, 'USAGE') AND has_table_privilege(relation, 'SELECT')) END
			FROM sources
			""")
	@Options(useCache = false)
	Boolean mesOriginalInboundAvailable();

	/**
	 * 批量读取已核授权范围的原报工。按报告、库存出生和初始入库流水的同一事务核原量。
	 *
	 * @param tenant 已核实际租户主键
	 * @param factory 已核实际工厂编码
	 * @param reportIds 已核末序范围的正常报工主键；空集合返回空
	 * @return 每个不同原报工主键一条原记账证据，缺证保留待核；可用于包括冲销行在内的历史明细
	 */
	List<OriginalInbound> findMesOriginalInbound(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("reportIds") List<Long> reportIds);

	/** 原线边库存账的发生量。后续冲销、WMS 净实收及质量结论分别依照原业务账核对。 */
	record OriginalInbound(
			/** 当前查询内的原报工主键文本。 */ String reportId,
			/** VERIFIED 为同事务的实际记账，PENDING 为原件缺失或不一致。 */ String state,
			/** 原报工单位，未找到本组织原报工时为空。 */ String unit,
			/** 初次记账正量，沿原单位，待核时为空。 */ BigDecimal quantity,
			/** 原报工出生主键文本，未留存时为空。 */ String reportBirthId,
			/** 实际出生库存主键文本，待核时为空。 */ String stockId,
			/** 实际初始入库流水主键文本，待核时为空。 */ String flowId,
			/** 原入库流水的本地记账时间，待核时为空。 */ LocalDateTime movedAt,
			/** 原证据未确认的核对原因。 */ String issue) {
	}
}
