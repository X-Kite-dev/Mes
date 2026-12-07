package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.mom.mes.dto.MesPhysicalTransformTraceDTO.Allocation;
import com.kitex.mom.mes.dto.MesPhysicalTransformTraceDTO.ExecutionSummary;
import com.kitex.mom.mes.dto.MesPhysicalTransformTraceDTO.Input;
import com.kitex.mom.mes.dto.MesPhysicalTransformTraceDTO.Output;
import com.kitex.mom.mes.dto.MesPhysicalTransformTraceDTO.ReleasedOrigin;
import com.kitex.mom.mes.dto.MesPhysicalTransformTraceDTO.Stock;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 以实际组织和库存主键读取已入账的转换凭证，不按同批次或同标识猜来源。 */
@Mapper
public interface MesPhysicalTransformTraceMapper {

	/** 兼容尚未安装放行后继证明的库，原转换追溯继续可读。 */
	@Select("SELECT to_regprocedure('mom_mes.read_transform_ng_released_origin_485(bigint,text,bigint)') IS NOT NULL")
	boolean releasedOriginInstalled();

	/** 投影本厂本条实际放行库存的原驻点、原流水和可用量，按 SQL 证据边读取。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT proof->>'stockId' AS stock_id, proof->>'outputId' AS output_id,
			    proof->>'executionId' AS execution_id, proof->>'materialCode' AS material_code,
			    proof->>'unit' AS unit, proof->>'identifier' AS identifier, proof->>'batch' AS batch,
			    proof->>'quantity' AS quantity, proof->>'birthFlowId' AS birth_flow_id,
			    proof->>'qualityCaseId' AS quality_case_id, proof->>'qualityReleaseReceiptId' AS quality_release_receipt_id,
			    proof->>'availableQuantity' AS available_quantity, proof->>'warehouseCode' AS warehouse_code,
			    proof->>'siteCode' AS site_code, proof->>'objectType' AS object_type, proof->>'locationCode' AS location_code,
			    proof->>'outputSpecKey' AS output_spec_key, proof->>'equivalentUnit' AS equivalent_unit,
			    proof->>'equivalentQuantity' AS equivalent_quantity
			FROM (SELECT mom_mes.read_transform_ng_released_origin_485(#{tenant}, #{factory}, #{stock}) AS proof) readback
			WHERE proof IS NOT NULL AND proof->>'stockId' = #{stock}::text
			""")
	ReleasedOrigin releasedOrigin(@Param("tenant") long tenant, @Param("factory") String factory, @Param("stock") long stock);

	String RELATIONS = """
			WITH relations AS (
			    SELECT i.execution_id, 'INPUT' AS relation
			    FROM mom_mes.mes_physical_transform_input i
			    WHERE (i.tenant_id,i.factory_code,i.stock_id)=(#{tenant},#{factory},#{stock})
			      AND i.del_flag='0'
			    UNION ALL
			    SELECT o.execution_id, 'OUTPUT' AS relation
			    FROM mom_mes.mes_physical_transform_output o
			    JOIN mom_mes.mes_warehouse_live_stock s
			      ON (s.tenant_id,s.factory_code,s.id,s.physical_transform_output_id)
			        =(o.tenant_id,o.factory_code,o.result_stock_id,o.id)
			    WHERE (o.tenant_id,o.factory_code,o.result_stock_id)=(#{tenant},#{factory},#{stock})
			      AND o.del_flag='0' AND o.disposition IN ('GOOD','NG')
			)
			""";

	String APPLIED_EXECUTIONS = """
			FROM relations r
			JOIN mom_mes.mes_physical_transform_execution e
			  ON (e.tenant_id,e.factory_code,e.id)=(#{tenant},#{factory},r.execution_id)
			JOIN mom_mes.mes_physical_transform_command c
			  ON (c.tenant_id,c.factory_code,c.id)=(e.tenant_id,e.factory_code,e.command_id)
			WHERE e.del_flag='0' AND e.status='APPLIED' AND c.del_flag='0' AND c.status='APPLIED'
			""";

	String SUMMARY_COLUMNS = """
			SELECT e.id::text AS execution_id,c.request_id,e.operation_type,r.relation,
			    e.applied_time::text AS applied_time,e.material_code,e.input_unit,e.output_unit,
			    trim_scale(e.input_quantity)::text AS input_quantity,trim_scale(e.good_quantity)::text AS good_quantity,
			    coalesce(trim_scale((to_jsonb(e)->>'ng_quantity')::numeric)::text,'0') AS ng_quantity,
			    trim_scale(e.scrap_quantity)::text AS scrap_quantity,
			    CASE WHEN to_jsonb(c)->>'command_version'='MES_PHYSICAL_TRANSFORM_COMMAND_V3'
			        OR (to_jsonb(c)->>'command_version'='MES_PHYSICAL_TRANSFORM_COMMAND_V4'
			            AND c.command_snapshot::jsonb->>'outputPolicyVersion'='MES_PHYSICAL_TRANSFORM_POLICY_V2')
			        THEN e.output_unit END AS equivalent_unit
			""";

	String MATCHING_INPUT_FLOW = """
			LEFT JOIN mom_mes.mes_warehouse_inout f
			  ON (f.tenant_id,f.factory_code,f.id,f.physical_transform_execution_id,f.source_stock_id)
			    =(i.tenant_id,i.factory_code,i.out_flow_id,i.execution_id,i.stock_id)
			 AND f.source_report_id IS NOT DISTINCT FROM i.source_report_id
			 AND f.operate_type='OUT' AND f.biz_type='physical_transform_out' AND f.del_flag='0'
			 AND f.physical_transform_output_id IS NULL
			 AND (f.operate_num,f.stock_before_num,f.stock_after_num,f.mat_unit)
			   =(i.quantity,i.before_quantity,i.after_quantity,i.unit)
			""";

	String MATCHING_OUTPUT_FLOW = """
			LEFT JOIN mom_mes.mes_warehouse_inout f
			  ON (f.tenant_id,f.factory_code,f.id,f.physical_transform_execution_id,f.physical_transform_output_id,f.source_stock_id)
			    =(o.tenant_id,o.factory_code,o.in_flow_id,o.execution_id,o.id,o.result_stock_id)
			 AND f.operate_type='IN' AND f.del_flag='0'
			 AND ((o.disposition='GOOD' AND f.biz_type='physical_transform_in' AND f.inspection_status='RELEASED')
			      OR (o.disposition='NG' AND f.biz_type='transform_ng_quarantine' AND f.inspection_status='PENDING'))
			 AND f.operate_num=o.quantity AND f.stock_before_num=0 AND f.stock_after_num=o.quantity
			 AND (to_jsonb(o)->>'output_spec_key' IS NULL
			      OR (f.mat_code,f.mat_unit)=(to_jsonb(o)->>'material_code',to_jsonb(o)->>'unit'))
			""";

	/** 部分升级环境允许原库存查询，并明确报告转换目录尚不可读。 */
	@Select("""
			SELECT to_regclass('mom_mes.mes_physical_transform_command') IS NOT NULL
			    AND to_regclass('mom_mes.mes_physical_transform_execution') IS NOT NULL
			    AND to_regclass('mom_mes.mes_physical_transform_input') IS NOT NULL
			    AND to_regclass('mom_mes.mes_physical_transform_output') IS NOT NULL
			    AND to_regclass('mom_mes.mes_physical_transform_allocation') IS NOT NULL
			""")
	boolean installed();

	/** 职责范围为线边在制品，已归零的库存行也可追溯。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT s.id::text AS stock_id,s.mat_barcode AS identifier,s.mat_code AS material_code,
			    s.mat_unit AS unit,trim_scale(s.num)::text AS quantity,
			    to_jsonb(s)->>'physical_transform_output_id' AS output_id,s.del_flag='1' AS archived
			FROM mom_mes.mes_warehouse_live_stock s
			WHERE (s.tenant_id,s.factory_code,s.id)=(#{tenant},#{factory},#{stock})
			  AND s.mat_detail_type='WIP' AND (s.del_flag='0' OR (s.del_flag='1' AND s.num=0))
			""")
	Stock stock(@Param("tenant") long tenant, @Param("factory") String factory, @Param("stock") long stock);

	/** 已有转换出生标记时，必须查到与之互相对应的永久输出和入库原件。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select(RELATIONS + "SELECT EXISTS (SELECT 1\n" + APPLIED_EXECUTIONS + """
			AND r.relation='OUTPUT' AND EXISTS (
			    SELECT 1 FROM mom_mes.mes_physical_transform_output o
			""" + MATCHING_OUTPUT_FLOW + """
			    WHERE (o.tenant_id,o.factory_code,o.execution_id,o.result_stock_id)=(e.tenant_id,e.factory_code,e.id,#{stock})
			      AND o.del_flag='0' AND o.disposition IN ('GOOD','NG') AND f.id IS NOT NULL
			      AND (NOT (to_jsonb(c)->>'command_version'='MES_PHYSICAL_TRANSFORM_COMMAND_V3'
			                 OR (to_jsonb(c)->>'command_version'='MES_PHYSICAL_TRANSFORM_COMMAND_V4'
			                     AND c.command_snapshot::jsonb->>'outputPolicyVersion'='MES_PHYSICAL_TRANSFORM_POLICY_V2'))
			           OR (to_jsonb(o)->>'output_spec_key' IS NOT NULL AND EXISTS (
			               SELECT 1 FROM mom_mes.mes_warehouse_live_stock s
			               WHERE (s.tenant_id,s.factory_code,s.id,s.physical_transform_output_id,s.mat_code,s.mat_unit)
			                   =(o.tenant_id,o.factory_code,o.result_stock_id,o.id,to_jsonb(o)->>'material_code',to_jsonb(o)->>'unit')
			           )))
			))
			""")
	boolean hasProvenOutput(@Param("tenant") long tenant, @Param("factory") String factory, @Param("stock") long stock);

	/** 结清归档库存须有同一库存的实际转换出库原件；此后经其他出库耗尽也保留历史。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select(RELATIONS + "SELECT EXISTS (SELECT 1\n" + APPLIED_EXECUTIONS + """
			AND r.relation='INPUT' AND EXISTS (
			    SELECT 1 FROM mom_mes.mes_physical_transform_input i
			""" + MATCHING_INPUT_FLOW + """
			    WHERE (i.tenant_id,i.factory_code,i.execution_id,i.stock_id)=(e.tenant_id,e.factory_code,e.id,#{stock})
			      AND i.del_flag='0' AND f.id IS NOT NULL
			))
			""")
	boolean hasProvenInput(@Param("tenant") long tenant, @Param("factory") String factory, @Param("stock") long stock);

	/** 计算该库存实际转换关系的完整条数，使用与翻页相同的关联条件。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select(RELATIONS + "SELECT count(*)\n" + APPLIED_EXECUTIONS)
	long count(@Param("tenant") long tenant, @Param("factory") String factory, @Param("stock") long stock);

	/** 由入账时间和实际主键稳定分页，投入和产出关系分别保留。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select(RELATIONS + SUMMARY_COLUMNS + APPLIED_EXECUTIONS + """
			ORDER BY e.applied_time DESC,e.id DESC,r.relation
			LIMIT #{size} OFFSET #{offset}
			""")
	List<ExecutionSummary> page(@Param("tenant") long tenant, @Param("factory") String factory, @Param("stock") long stock,
			@Param("size") int size, @Param("offset") long offset);

	/** 通过同一库存关联定位原执行，不能用 URL 的其他执行 ID 查看无关单据。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select(RELATIONS + SUMMARY_COLUMNS + APPLIED_EXECUTIONS + "AND e.id=#{execution}")
	ExecutionSummary execution(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("stock") long stock, @Param("execution") long execution);

	/** 用同一件永久 OUT 取当时的条码和实际扣减，缺原件时保留空流水供上层报错。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT i.id::text AS input_id,i.stock_id::text AS stock_id,i.source_report_id::text AS source_report_id,
			    f.mat_barcode AS identifier,trim_scale(i.quantity)::text AS quantity,
			    trim_scale(i.before_quantity)::text AS before_quantity,trim_scale(i.after_quantity)::text AS after_quantity,
			    f.id::text AS out_flow_id,
			    to_jsonb(i)->>'quality_origin_case_id' AS quality_origin_case_id,
			    to_jsonb(i)->>'quality_release_receipt_id' AS quality_release_receipt_id,
			    to_jsonb(i)->>'source_birth_flow_id' AS source_birth_flow_id
			FROM mom_mes.mes_physical_transform_input i
			""" + MATCHING_INPUT_FLOW + """
			WHERE (i.tenant_id,i.factory_code,i.execution_id)=(#{tenant},#{factory},#{execution}) AND i.del_flag='0'
			ORDER BY i.id
			""")
	List<Input> inputs(@Param("tenant") long tenant, @Param("factory") String factory, @Param("execution") long execution);

	/** 只读正式投入永久冻结的原放行与上游分配，同时核实际隔离根库存存在。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT src.body AS snapshot, i.source_fingerprint, o.result_stock_id::text AS source_output_stock_id
			FROM mom_mes.mes_physical_transform_input i
			JOIN mom_mes.mes_physical_transform_execution e
			  ON (e.tenant_id,e.factory_code,e.id)=(i.tenant_id,i.factory_code,i.execution_id)
			JOIN mom_mes.mes_physical_transform_command c
			  ON (c.tenant_id,c.factory_code,c.id)=(e.tenant_id,e.factory_code,e.command_id)
			JOIN mom_mes.mes_physical_transform_source_hold h
			  ON (h.tenant_id,h.factory_code,h.command_id,h.id,h.frozen_fingerprint)
			     =(e.tenant_id,e.factory_code,c.id,e.hold_id,e.hold_fingerprint)
			CROSS JOIN LATERAL (
			    SELECT (h.frozen_snapshot::jsonb->>'sourceBundleSnapshot')::jsonb
			           #>>'{sources,0,sourceSnapshot}' AS body
			) src
			JOIN mom_mes.mes_physical_transform_output o
			  ON (o.id,o.execution_id,o.tenant_id,o.factory_code)
			     =((src.body::jsonb#>>'{releaseOrigin,outputId}')::bigint,
			       (src.body::jsonb#>>'{releaseOrigin,executionId}')::bigint,
			       i.tenant_id,i.factory_code)
			JOIN mom_mes.mes_warehouse_live_stock s
			  ON (s.id,s.tenant_id,s.factory_code,s.physical_transform_output_id)
			     =(o.result_stock_id,o.tenant_id,o.factory_code,o.id)
			WHERE (i.tenant_id,i.factory_code,i.execution_id)=(#{tenant},#{factory},#{execution})
			  AND i.del_flag='0' AND i.source_report_id IS NULL AND e.status='APPLIED'
			  AND c.status='APPLIED' AND h.status='APPLIED' AND o.disposition='NG' AND o.del_flag='0'
			  AND c.command_version='MES_PHYSICAL_TRANSFORM_COMMAND_V4'
			  AND h.frozen_fingerprint=encode(sha256(convert_to(h.hold_version||'|'||h.frozen_snapshot,'UTF8')),'hex')
			""")
	ReleasedBasis releasedBasis(@Param("tenant") long tenant, @Param("factory") String factory, @Param("execution") long execution);

	/** 投入原文、原指纹及已经精确关联的上游隔离库存。 */
	record ReleasedBasis(String snapshot, String sourceFingerprint, String sourceOutputStockId) {
	}

	/** 逐项读取实际产出。合格和待判实物核出生流水，报废与缺位只返回正式输出原件。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT o.id::text AS output_id,o.output_key,o.identifier,o.object_type,o.disposition,o.position_code,
			    trim_scale(o.quantity)::text AS quantity,o.result_stock_id::text AS result_stock_id,f.id::text AS in_flow_id,
			    to_jsonb(o)->>'output_spec_key' AS output_spec_key,to_jsonb(o)->>'material_code' AS material_code,
			    to_jsonb(o)->>'unit' AS unit,trim_scale((to_jsonb(o)->>'equivalent_quantity')::numeric)::text AS equivalent_quantity
			FROM mom_mes.mes_physical_transform_output o
			""" + MATCHING_OUTPUT_FLOW + """
			WHERE (o.tenant_id,o.factory_code,o.execution_id)=(#{tenant},#{factory},#{execution}) AND o.del_flag='0'
			ORDER BY o.id
			""")
	List<Output> outputs(@Param("tenant") long tenant, @Param("factory") String factory, @Param("execution") long execution);

	/** 返回原本行保存的全部当量边，由同一只读事务核对各输出的守恒量。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT a.id::text AS allocation_id,i.stock_id::text AS stock_id,o.output_key,
			    trim_scale(a.equivalent_quantity)::text AS quantity
			FROM mom_mes.mes_physical_transform_allocation a
			LEFT JOIN mom_mes.mes_physical_transform_input i
			  ON (i.tenant_id,i.factory_code,i.execution_id,i.id,i.stock_id)
			    =(a.tenant_id,a.factory_code,a.execution_id,a.input_id,a.stock_id)
			 AND i.del_flag='0'
			LEFT JOIN mom_mes.mes_physical_transform_output o
			  ON (o.tenant_id,o.factory_code,o.execution_id,o.id,o.output_key)
			    =(a.tenant_id,a.factory_code,a.execution_id,a.output_id,a.output_key)
			 AND o.del_flag='0'
			WHERE (a.tenant_id,a.factory_code,a.execution_id)=(#{tenant},#{factory},#{execution}) AND a.del_flag='0'
			ORDER BY a.id
			""")
	List<Allocation> allocations(@Param("tenant") long tenant, @Param("factory") String factory, @Param("execution") long execution);
}
