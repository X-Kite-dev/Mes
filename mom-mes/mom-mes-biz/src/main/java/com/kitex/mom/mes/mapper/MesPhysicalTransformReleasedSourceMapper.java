package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import lombok.Data;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 放行实物再次转换只读来源及实际目标派工的按组织查询。申请者身份由服务单独取得。
 */
@Mapper
public interface MesPhysicalTransformReleasedSourceMapper {

	String TARGET_ROWS = """
			SELECT a.id AS arrange_id,a.code AS arrange_code,a.task_code,p.id AS produce_task_id,p.code AS produce_task_code,
			    a.actual_worksite_code AS worksite_code,a.mat_code AS material_code,a.route_code AS process_code,
			    p.route_name AS process_name,
			    a.source_route_node_code AS route_node_code,a.execution_template_id,a.execution_template_version,
			    a.execution_template_code,a.execution_policy_snapshot,a.report_mode,t.id AS task_id,t.process_route_id,
			    t.process_route_code,t.process_route_snapshot
			FROM mom_mes.mes_task_arrange a
			JOIN mom_mes.mes_task t
			    ON (t.tenant_id,t.factory_code,t.code,t.mat_code)=(a.tenant_id,a.factory_code,a.task_code,a.mat_code)
			JOIN mom_mes.mes_produce_task p
			    ON (p.tenant_id,p.factory_code,p.task_code,p.code,p.mat_code,p.route_code,p.source_route_node_code)
			       =(a.tenant_id,a.factory_code,a.task_code,a.produce_task_code,a.mat_code,a.route_code,a.source_route_node_code)
			    AND (p.process_route_id,p.process_route_code,p.process_route_snapshot)
			       =(t.process_route_id,t.process_route_code,t.process_route_snapshot)
			WHERE (a.tenant_id,a.factory_code)=(#{tenant},#{factory})
			    AND t.del_flag='0' AND p.del_flag='0' AND a.del_flag='0'
			    AND t.status IN ('DISPATCH','PRODUCT') AND p.status='PRODUCT' AND a.status='PRODUCT'
			    AND nullif(btrim(a.actual_worksite_code),'') IS NOT NULL
			    AND nullif(btrim(a.source_route_node_code),'') IS NOT NULL
			    AND a.execution_policy_snapshot IS NOT NULL AND a.execution_template_id>0
			""";

	/**
	 * 探测能力是否存在，支持旧数据库先运行新服务的只读兼容。
	 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT to_regprocedure('mom_mes.physical_transform_release_reconversion_ready_490()') IS NOT NULL
				AND to_regprocedure('mom_mes.transform_released_source_eligible_490(bigint,text,bigint)') IS NOT NULL
			""")
	Boolean installed();

	/**
	 * 原生数量、追溯与放行子行增减 guard 全章部署才启用下一次转换。
	 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("SELECT mom_mes.physical_transform_release_reconversion_ready_490()")
	Boolean ready();

	/**
	 * 获取真实异岗放行后仍可整份转换的来源及完整原分配。结果为空表示实际状态不适用。
	 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("SELECT mom_mes.transform_released_source_eligible_490(#{tenant},#{factory},#{stockId})::text")
	String releasedSource(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("stockId") Long stockId);

	/**
	 * 新观察应提示活动转换占用；原已占用命令执行时仍由永久占用守卫核对归属。
	 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT EXISTS (
			    SELECT 1 FROM mom_mes.mes_physical_transform_source_claim c
			    WHERE (c.tenant_id,c.factory_code,c.status,c.del_flag)=(#{tenant},#{factory},'HELD','0')
			        AND ((c.identity_type,c.identity_key)=('STOCK_ID',#{stockId})
			            OR (c.identity_type,c.identity_key)=('IDENTIFIER',#{identifier}))
			)
			""")
	Boolean activelyClaimed(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("stockId") String stockId, @Param("identifier") String identifier);

	/**
	 * 同厂候选按实际派工字段查找，后续还要逐条核原冻结工程及放行实物单位。
	 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select(TARGET_ROWS + """
			    AND a.mat_code=#{materialCode}
			    AND (CAST(#{keyword} AS text) IS NULL
			        OR strpos(lower(a.code),lower(#{keyword}))>0 OR strpos(lower(a.task_code),lower(#{keyword}))>0)
			    AND (CAST(#{arrangeId} AS bigint) IS NULL OR a.id=#{arrangeId})
			    AND (CAST(#{worksiteCode} AS text) IS NULL OR a.actual_worksite_code=#{worksiteCode})
			ORDER BY a.id DESC LIMIT #{limit} OFFSET #{offset}
			""")
	List<TargetRow> candidates(@Param("tenant") Long tenant, @Param("factory") String factory,
							  @Param("materialCode") String materialCode, @Param("keyword") String keyword,
							  @Param("arrangeId") Long arrangeId, @Param("worksiteCode") String worksiteCode,
							  @Param("limit") int limit, @Param("offset") int offset);

	/**
	 * 首次定位同厂精确派工，只为随后取得真实父工单锁。
	 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select(TARGET_ROWS + " AND a.id=#{arrangeId} ORDER BY t.id,p.id LIMIT 2")
	List<TargetRow> target(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("arrangeId") Long arrangeId);

	/**
	 * 取得真实父工单锁后，不等待地读取目标派工、工单、工序任务的当前行。
	 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select(TARGET_ROWS + " AND a.id=#{arrangeId} ORDER BY t.id,p.id LIMIT 2 FOR UPDATE OF t,p,a NOWAIT")
	List<TargetRow> lockedTarget(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("arrangeId") Long arrangeId);

	/**
	 * 内部实际派工、工单及工序任务联合投影，完整原快照用于工程匹配。
	 */
	@Data
	class TargetRow {
		/** 目标派工 ID。 */
		private Long arrangeId;
		/** 目标派工编码。 */
		private String arrangeCode;
		/** 目标生产工单 ID。 */
		private Long taskId;
		/** 目标生产工单编码。 */
		private String taskCode;
		/** 目标工序任务 ID。 */
		private Long produceTaskId;
		/** 目标工序任务编码。 */
		private String produceTaskCode;
		/** 实际开工工位。 */
		private String worksiteCode;
		/** 当前派工的产品物料。 */
		private String materialCode;
		/** 实际工序编码。 */
		private String processCode;
		/** 目标工序任务上的原工序名称；原历史未记录时可为空。 */
		private String processName;
		/** 真实稳定路线节点编码。 */
		private String routeNodeCode;
		/** 原派工冻结模板 ID。 */
		private Long executionTemplateId;
		/** 原派工冻结模板版本。 */
		private Integer executionTemplateVersion;
		/** 原派工冻结模板编码。 */
		private String executionTemplateCode;
		/** 原派工的完整冻结正文。 */
		private String executionPolicySnapshot;
		/** 真实派工的报工对象模式。 */
		private String reportMode;
		/** 工单实际路线 ID。 */
		private Long processRouteId;
		/** 工单实际路线编码。 */
		private String processRouteCode;
		/** 工单实际路线原全文。 */
		private String processRouteSnapshot;
	}
}
