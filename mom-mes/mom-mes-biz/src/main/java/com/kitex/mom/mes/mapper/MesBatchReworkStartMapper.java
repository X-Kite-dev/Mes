package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 按已核实的派工和工位接收凭证读取并登记批返工首次开工。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface MesBatchReworkStartMapper {

	/** 当前真实派工的待开工状态或指定原号提交的首次结果。 */
	@Select("""
			SELECT CAST(mom_mes.batch_rework_start_575(#{tenant}, #{factory}, #{arrangeId},
			    CAST(#{action} AS uuid)) AS text)
			""")
	@Options(useCache = false)
	String read(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("arrangeId") long arrangeId, @Param("action") String action);

	/** 持真实派工根和实物锁，绑定本次首次开工、原签收动作和实际操作人。 */
	@Select(value = """
			SELECT CAST(mom_mes.begin_batch_rework_start_575(#{tenant}, #{factory}, #{arrangeId},
			    CAST(#{action} AS uuid), #{actor}, #{worker}, #{worksite}, CAST(#{stationAction} AS uuid)) AS text)
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String begin(@Param("tenant") long tenant, @Param("factory") String factory, @Param("arrangeId") long arrangeId,
			@Param("action") String action, @Param("actor") long actor, @Param("worker") String worker,
			@Param("worksite") String worksite, @Param("stationAction") String stationAction);

	/** 同事务返回真实开工、工时首段和物料核验的首笔正式回执。 */
	@Select(value = """
			SELECT CAST(mom_mes.finish_batch_rework_start_575(#{tenant}, #{factory}, #{arrangeId},
			    CAST(#{action} AS uuid), #{actor}) AS text)
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String finish(@Param("tenant") long tenant, @Param("factory") String factory, @Param("arrangeId") long arrangeId,
			@Param("action") String action, @Param("actor") long actor);
}
