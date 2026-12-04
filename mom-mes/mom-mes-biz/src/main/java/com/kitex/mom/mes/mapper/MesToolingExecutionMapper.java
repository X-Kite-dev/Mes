package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.kitex.mom.mes.entity.MesToolingExecutionEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 派工工装执行账与正式返工轮次回读。 */
@Mapper
public interface MesToolingExecutionMapper extends BaseMapper<MesToolingExecutionEntity> {

	/** 0 表示旧协议，1 表示新协议可调用，-1 表示迁移或运行权限不完整。 */
	@Select("""
			SELECT CASE count(*) WHEN 0 THEN 0 ELSE CASE WHEN count(*)=4
				AND count(*) FILTER (WHERE (column_name,data_type) IN (
					('completion_version','integer'),('reused_fixed_ledger_id','bigint'),
					('reused_fixed_request_id','character varying'),('reused_fixed_arrange_code','character varying')))=4
				AND EXISTS (SELECT 1 FROM information_schema.routines
					WHERE routine_schema='mom_mes' AND routine_name='piece_rework_tooling_scope_466')
				THEN 1 ELSE -1 END END
			FROM information_schema.columns
			WHERE table_schema='mom_mes' AND table_name='mes_tooling_execution'
			  AND column_name IN ('completion_version','reused_fixed_ledger_id',
					'reused_fixed_request_id','reused_fixed_arrange_code')
			""")
	int reworkAttemptSchema();

	/** 读取原派工真实工装轮次。写入调用者须已持有原工单及派工锁。 */
	@Select("SELECT mom_mes.piece_rework_tooling_scope_466(#{tenant}, #{factory}, #{arrange})::text")
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String reworkAttempt(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("arrange") Long arrange);

	/** 正轮领还要求当前原账和实际库存、报工、结算守卫均已部署。 */
	@Select("SELECT mom_mes.piece_rework_tooling_ready_466()")
	Boolean reworkAttemptReady();

	/** 新数据库精确读各轮流水。旧数据库继续使用基础实体字段查询。 */
	@Select("""
			SELECT e.* FROM mom_mes.mes_tooling_execution e
			WHERE (e.tenant_id,e.factory_code,e.task_code,e.produce_task_code,e.arrange_code)
				=(#{tenant},#{factory},#{task},#{operation},#{arrange}) AND e.del_flag='0'
			ORDER BY e.completion_version,e.tooling_code,e.id
			""")
	List<MesToolingExecutionEntity> attemptHistory(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("task") String task, @Param("operation") String operation, @Param("arrange") String arrange);
}
