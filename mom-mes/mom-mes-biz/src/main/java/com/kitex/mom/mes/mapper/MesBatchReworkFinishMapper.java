package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;

/** 沿实际派工的报工、开工及时间履历核对或登记批返工完工原件。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface MesBatchReworkFinishMapper {

	/** 当前实物报工及完工资格，或者按原动作回读已提交的完工。 */
	@Select("""
			SELECT CAST(mom_mes.batch_rework_finish_577(#{tenant}, #{factory}, #{arrangeId},
			    CAST(#{action} AS uuid)) AS text)
			""")
	@Options(useCache = false)
	String read(@Param("tenant") long tenant, @Param("factory") String factory, @Param("arrangeId") long arrangeId,
			@Param("action") String action);

	/** 锁定原实物报工、实际生产首段和本次完工动作。 */
	@Select(value = """
			SELECT CAST(mom_mes.begin_batch_rework_finish_577(#{tenant}, #{factory}, #{arrangeId},
			    CAST(#{action} AS uuid), #{actor}, #{worker}, #{worksite}, CAST(#{startAction} AS uuid), #{finishTime})
			    AS text)
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String begin(@Param("tenant") long tenant, @Param("factory") String factory, @Param("arrangeId") long arrangeId,
			@Param("action") String action, @Param("actor") long actor, @Param("worker") String worker,
			@Param("worksite") String worksite, @Param("startAction") String startAction,
			@Param("finishTime") LocalDateTime finishTime);

	/** 核对实际完工、配额及待复检库存成员后保存业务回执。 */
	@Select(value = """
			SELECT CAST(mom_mes.finish_batch_rework_finish_577(#{tenant}, #{factory}, #{arrangeId},
			    CAST(#{action} AS uuid), #{actor}) AS text)
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String finish(@Param("tenant") long tenant, @Param("factory") String factory, @Param("arrangeId") long arrangeId,
			@Param("action") String action, @Param("actor") long actor);
}
