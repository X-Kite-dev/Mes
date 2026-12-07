package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 按已验组织查询批返工原派工候选，并锁定实物及下达原件。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface MesBatchReworkDispatchMapper {

	/** 核对当前数据库的首次派工和原件守卫是否已安装。 */
	@Select("SELECT mom_mes.batch_rework_dispatch_ready_573()")
	@Options(useCache = false)
	Boolean ready();

	/** 批量读取当前页内已有下达回执且原工序仍待派工的工单主键。 */
	@Select("""
			<script>
			SELECT t.id
			FROM mom_mes.mes_task t
			JOIN mom_mes.mes_produce_task o
			  ON (o.tenant_id, o.factory_code, o.task_code) = (t.tenant_id, t.factory_code, t.code)
			CROSS JOIN LATERAL (SELECT mom_mes.batch_rework_issue_572(t.tenant_id, t.factory_code, t.id, NULL) AS body) issue
			WHERE t.tenant_id = #{tenant} AND t.factory_code = #{factory} AND t.del_flag = '0'
			  AND t.status = 'ISSUE' AND t.rework_request_id LIKE 'QMS-RW-BATCH-%'
			  AND o.del_flag = '0' AND o.status = 'WAIT'
			  AND issue.body-&gt;&gt;'state' = 'ISSUED' AND issue.body-&gt;&gt;'operationId' = o.id::text
			  AND issue.body-&gt;&gt;'operationCode' = o.code
			  AND t.id IN
			  <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
			</script>
			""")
	@Options(useCache = false)
	List<Long> readyWorkOrders(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("ids") List<Long> ids);

	/** 持正式生产根锁重新证明第572节原工序和隔离实物，返回本次可整批派工的原件。 */
	@Select(value = """
			SELECT CAST(mom_mes.lock_batch_rework_dispatch_573(#{tenant}, #{factory}, #{taskCode}) AS text)
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String lock(@Param("tenant") long tenant, @Param("factory") String factory, @Param("taskCode") String taskCode);
}
