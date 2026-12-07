package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 逐件返工原件移交与复检前核账。
 */
@Mapper
public interface MesPieceReworkExecutionMapper {

	/** 启用前确认数据库已经具备逐件库存移交协议。 */
	@Select("SELECT to_regprocedure('mom_mes.piece_rework_execution_origin_457(bigint,text,bigint)') IS NOT NULL")
	boolean installed();

	/**
	 * @param applicationId 原逐件返工申请主键
	 * @param sourceReportId 原判退实物的 MES 报工主键
	 * @param canonical 原件规范码，可能不同于现场实扫外码
	 */
	record Origin(Long applicationId, Long sourceReportId, String canonical) {
	}

	/** 读取同组织正式返工子单的原件，普通返工没有逐件关联时返回空。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT application_id, source_report_id, canonical
			FROM mom_mes.piece_rework_execution_origin_457(#{tenant}, #{factory}, #{taskId})
			""")
	Origin origin(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("taskId") Long taskId);

	/** 登记本件移交。数据库用同事务的实际报工及库存出生核证并形成原件出库。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Insert("""
			INSERT INTO mom_mes.mes_rework_piece_execution
				(application_id, tenant_id, factory_code, rework_task_id, rework_report_id, outflow_id)
			VALUES (#{application}, #{tenant}, #{factory}, #{task}, #{report}, #{outflow})
			""")
	int post(@Param("application") Long application, @Param("tenant") Long tenant,
			@Param("factory") String factory, @Param("task") Long task, @Param("report") Long report,
			@Param("outflow") Long outflow);

	/** 复检须沿本件实际移交对应的返工产出工序。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT EXISTS (
				SELECT 1 FROM mom_mes.mes_rework_piece_execution e
				WHERE e.tenant_id=#{tenant} AND e.factory_code=#{factory} AND e.rework_task_id=#{task}
					AND e.application_id=#{application} AND e.produce_task_code=#{operation}
					AND EXISTS (SELECT 1 FROM mom_mes.mes_task_report r
						WHERE r.id=e.rework_report_id AND r.tenant_id=e.tenant_id AND r.factory_code=e.factory_code
							AND r.status='EFFECTIVE' AND r.del_flag='0'))
			""")
	boolean hasExecution(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("task") Long task,
			@Param("application") Long application, @Param("operation") String operation);
}
