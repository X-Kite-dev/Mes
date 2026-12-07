package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.mom.mes.entity.MesInspectionGenRecordEntity;
import com.kitex.mom.mes.entity.MesQualityStockProofEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 读取实物转换原工序的实际报检集合和本地永久发送账。 */
@Mapper
public interface MesPhysicalTransformQualityMapper {

	/** 旧库缺少质量保全结构时停在来源预检，无需调用尚未部署的函数。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT to_regprocedure('mom_mes.mom_qms_inspection_command_ready_v1()') IS NOT NULL
			   AND to_regprocedure('mom_mes.mom_inspection_revision_admission_ready_v1()') IS NOT NULL
			   AND to_regprocedure('mom_mes.mom_inspection_revision_execution_ready_v1()') IS NOT NULL
			   AND to_regclass('mom_mes.mes_disposition_return_hold') IS NOT NULL
			""")
	boolean localQualityCatalog();

	/** 已收件与已应用是两个阶段，需检来源必须具备正式应用结构。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("SELECT to_regprocedure('mom_mes.mom_inspection_event_application_ready_v1()') IS NOT NULL")
	boolean inspectionApplicationCatalog();

	/** 旧库只有库存状态变化记录时，不能借报工标签补算实际放行来源。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT EXISTS (
			    SELECT 1 FROM pg_catalog.pg_attribute
			    WHERE attrelid=to_regclass('mom_mes.mes_quality_stock_proof')
			      AND attname='inspection_event_id' AND attnum>0 AND NOT attisdropped
			)
			""")
	boolean stockProofCatalog();

	/** 只读实际生成的库存行及其原报工对应的唯一质量转换凭证。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT * FROM mom_mes.mes_quality_stock_proof
			WHERE tenant_id=#{tenant} AND factory_code=#{factory}
			  AND source_report_id=#{report} AND result_stock_id=#{stock}
			LIMIT 2
			""")
	List<MesQualityStockProofEntity> releaseProof(@Param("tenant") Long tenant,
			@Param("factory") String factory, @Param("report") Long report, @Param("stock") Long stock);

	/** 读整个实际工序，包含未生成检验及追加检验，不只读通过的历史任务。 */
	@Select("""
			SELECT * FROM mom_mes.mes_inspection_gen_record
			WHERE tenant_id=#{tenant} AND factory_code=#{factory} AND produce_task_code=#{operation} AND del_flag='0'
			ORDER BY id LIMIT 1001
			""")
	List<MesInspectionGenRecordEntity> generations(@Param("tenant") Long tenant,
			@Param("factory") String factory, @Param("operation") String operation);

	/** 已发未知、已登记未发或者已回执未关联生成记录均不能视为原工序已放行。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT EXISTS (
			    SELECT 1 FROM mom_mes.mes_qms_inspection_command c
			    WHERE c.tenant_id=#{tenant} AND c.factory_code=#{factory} AND c.source_task_code=#{operation}
			      AND (c.status IS DISTINCT FROM 'QMS_CONFIRMED' OR c.del_flag IS DISTINCT FROM '0'
			        OR NOT EXISTS (
			            SELECT 1 FROM mom_mes.mes_inspection_gen_record g
			            WHERE g.tenant_id=c.tenant_id AND g.factory_code=c.factory_code
			              AND g.produce_task_code=c.source_task_code AND g.source_request_id=c.request_id
			              AND g.inspection_id=c.qms_task_id AND g.gen_flag='1' AND g.del_flag='0'))
			)
			""")
	boolean unresolvedInspectionCommand(@Param("tenant") Long tenant,
			@Param("factory") String factory, @Param("operation") String operation);
}
