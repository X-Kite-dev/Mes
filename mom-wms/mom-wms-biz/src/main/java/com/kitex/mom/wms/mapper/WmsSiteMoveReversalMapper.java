package com.kitex.mom.wms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 在当前请求事务内调用带显式组织条件的权威反向移库凭证。 */
@Mapper
public interface WmsSiteMoveReversalMapper {

	/** 在旧库检查功能入口是否存在，避免执行不存在的数据库函数。 */
	@Select("SELECT to_regprocedure('mom_wms.site_move_reversal_ready_478()') IS NOT NULL")
	boolean installed();

	/** 权威凭证和库存保护完整部署时可受理新动作。 */
	@Select("SELECT mom_wms.site_move_reversal_ready_478()")
	boolean ready();

	/** 沿当前实际仓和原单主键读取拟复位库存及准入原因。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT mom_wms.preview_site_move_reversal_478(#{tenant},#{factory},#{warehouse},#{originalMoveId})::text
			""")
	String preview(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("warehouse") String warehouse,
			@Param("originalMoveId") Long originalMoveId);

	/** 锁定原移库凭证、同一实物与原库位，实际登记或读取原请求的永久回执。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
	@Select(value = """
			SELECT mom_wms.apply_site_move_reversal_478(#{tenant},#{factory},#{warehouse},#{originalMoveId},
			    #{currentStockId},#{request},#{reason},#{actorId},#{actor},#{reversalMoveId},#{reversalStockId})::text
			""", affectData = true)
	String apply(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("warehouse") String warehouse,
			@Param("originalMoveId") Long originalMoveId, @Param("currentStockId") Long currentStockId,
			@Param("request") String request, @Param("reason") String reason, @Param("actorId") Long actorId,
			@Param("actor") String actor, @Param("reversalMoveId") Long reversalMoveId,
			@Param("reversalStockId") Long reversalStockId);

	/** 按请求号、原移库主键或反向移库主键读取本仓已确认的永久回执。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT mom_wms.read_site_move_reversal_478(#{tenant},#{factory},#{warehouse},
			    #{request,jdbcType=VARCHAR},#{originalMoveId,jdbcType=BIGINT})::text
			""")
	String read(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("warehouse") String warehouse,
			@Param("request") String request, @Param("originalMoveId") Long originalMoveId);
}
