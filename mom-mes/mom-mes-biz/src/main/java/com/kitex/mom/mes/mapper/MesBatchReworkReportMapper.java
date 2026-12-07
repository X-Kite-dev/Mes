package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;

/** 在同一实际派工范围内核定原判退份额并回读原生报工。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface MesBatchReworkReportMapper {

	/** 当前凭证余额或指定动作的已提交原回执。 */
	@Select("""
			SELECT CAST(mom_mes.batch_rework_report_576(#{tenant}, #{factory}, #{arrangeId},
			    CAST(#{action} AS uuid)) AS text)
			""")
	@Options(useCache = false)
	String read(@Param("tenant") long tenant, @Param("factory") String factory, @Param("arrangeId") long arrangeId,
			@Param("action") String action);

	/** 核定原开工、员工、工位和本次实际选择的原库存份额。 */
	@Select(value = """
			SELECT CAST(mom_mes.begin_batch_rework_report_576(#{tenant}, #{factory}, #{arrangeId},
			    CAST(#{action} AS uuid), #{actor}, #{worker}, #{worksite}, CAST(#{startAction} AS uuid),
			    #{quantity}, CAST(#{parts} AS jsonb)) AS text)
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String begin(@Param("tenant") long tenant, @Param("factory") String factory, @Param("arrangeId") long arrangeId,
			@Param("action") String action, @Param("actor") long actor, @Param("worker") String worker,
			@Param("worksite") String worksite, @Param("startAction") String startAction,
			@Param("quantity") BigDecimal quantity, @Param("parts") String parts);

	/** 原生报工及待复检库存形成后，完成原实物扣减并回读正式结果。 */
	@Select(value = """
			SELECT CAST(mom_mes.finish_batch_rework_report_576(#{tenant}, #{factory}, #{arrangeId},
			    CAST(#{action} AS uuid), #{actor}) AS text)
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String finish(@Param("tenant") long tenant, @Param("factory") String factory, @Param("arrangeId") long arrangeId,
			@Param("action") String action, @Param("actor") long actor);
}
