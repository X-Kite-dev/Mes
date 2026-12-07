package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 按真实派工、受信组织和原动作核对批返工到站实物。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface MesBatchReworkStationMapper {

	/** 读取当前实际派工的到站原件，或指定已提交的原动作。 */
	@Select("""
			SELECT CAST(mom_mes.batch_rework_station_receipt_574(#{tenant}, #{factory}, #{arrangeId},
			    CAST(#{action} AS uuid)) AS text)
			""")
	@Options(useCache = false)
	String read(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("arrangeId") long arrangeId, @Param("action") String action);

	/** 持工单根锁和派工行锁，核实正式派工、实点及原实物。 */
	@Select(value = """
			SELECT CAST(mom_mes.begin_batch_rework_station_574(#{tenant}, #{factory}, #{arrangeId},
			    CAST(#{action} AS uuid), #{actor}, #{worker}, #{worksite}, CAST(#{checks} AS jsonb)) AS text)
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String begin(@Param("tenant") long tenant, @Param("factory") String factory, @Param("arrangeId") long arrangeId,
			@Param("action") String action, @Param("actor") long actor, @Param("worker") String worker,
			@Param("worksite") String worksite, @Param("checks") String checks);

	/** 只有同事务真实派工已在该工位接收后才能保存永久回执。 */
	@Select(value = """
			SELECT CAST(mom_mes.finish_batch_rework_station_574(#{tenant}, #{factory}, #{arrangeId},
			    CAST(#{action} AS uuid), #{actor}) AS text)
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String finish(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("arrangeId") long arrangeId, @Param("action") String action, @Param("actor") long actor);
}
