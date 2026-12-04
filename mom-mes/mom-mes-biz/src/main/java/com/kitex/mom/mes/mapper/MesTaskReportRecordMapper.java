package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.kitex.mom.mes.entity.MesTaskReportRecordEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 生产报工-操作明细
 *
 * @author kitex
 * @since 2025-05-06
 */
@Mapper
public interface MesTaskReportRecordMapper extends BaseMapper<MesTaskReportRecordEntity> {
	/** 原主报工所属的完整业务编码，以及唯一派工的精确文本身份。 */
	record OriginalDispatch(Long reportId, String taskCode, String produceTaskCode, String arrangeCode, String arrangeId) {
	}

	/**
	 * 仅从当前组织的主报工反查原工单、工序、派工。历史同码或任一来源不可核时不给直达主键。
	 * @param tenant 当前认证租户
	 * @param factory 当前已核读权限的工厂
	 * @param reportIds 当前页原主报工主键，由服务保证非空
	 * @return 已核实的原报工及其唯一原派工
	 */
	@Select("""
			<script>
			SELECT r.id AS report_id, r.task_code, r.produce_task_code, r.arrange_code, a.id::text AS arrange_id
			FROM mom_mes.mes_task_report r
			JOIN LATERAL (
			    SELECT min(d.id) AS id
			    FROM mom_mes.mes_task_arrange d
			    WHERE (d.tenant_id, d.factory_code, d.task_code, d.produce_task_code, d.code)
			        = (r.tenant_id, r.factory_code, r.task_code, r.produce_task_code, r.arrange_code)
			    HAVING count(*) = 1 AND bool_and(d.del_flag = '0') IS TRUE
			) a ON a.id > 0
			WHERE (r.tenant_id, r.factory_code, r.del_flag) = (#{tenant}, #{factory}, '0')
			    AND r.id IN
			    <foreach collection="reportIds" item="reportId" open="(" separator="," close=")">#{reportId}</foreach>
			    AND EXISTS (
			        SELECT 1
			        FROM mom_mes.mes_task t
			        WHERE (t.tenant_id, t.factory_code, t.code) = (r.tenant_id, r.factory_code, r.task_code)
			        HAVING count(*) = 1 AND bool_and(t.del_flag = '0') IS TRUE
			    )
			    AND EXISTS (
			        SELECT 1
			        FROM mom_mes.mes_produce_task p
			        WHERE (p.tenant_id, p.factory_code, p.task_code, p.code)
			            = (r.tenant_id, r.factory_code, r.task_code, r.produce_task_code)
			        HAVING count(*) = 1 AND bool_and(p.del_flag = '0') IS TRUE
			    )
			</script>
			""")
	List<OriginalDispatch> originalDispatches(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("reportIds") List<Long> reportIds);
}
