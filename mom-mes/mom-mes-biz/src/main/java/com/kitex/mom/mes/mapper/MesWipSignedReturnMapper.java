package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 委外接续单件已签收退回和后续报工冲销的精确实物依据。 */
@Mapper
public interface MesWipSignedReturnMapper {

	/** 旧环境未部署时，保留原在制转运和报工冲销的条件。 */
	@Select("SELECT to_regprocedure('mom_mes.outsource_signed_return_ready_526()') IS NOT NULL")
	boolean installed();

	/** 两个方向正反向库存及原审批保护同时就绪才开展新事务。 */
	@Select("SELECT mom_mes.outsource_signed_return_ready_526()")
	boolean ready();

	/** 原已签收转运或其接收库存只可匹配当前工厂的一笔可退回实物。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT mom_mes.outsource_signed_return_basis_526(#{tenant}, #{factory},
			    CAST(#{stock} AS bigint), CAST(#{original} AS bigint))::text
			""")
	String basis(@Param("tenant") long tenant, @Param("factory") String factory, @Param("stock") Long stock,
			@Param("original") Long original);

	/** 已受理的新退回单只沿它冻结的原正向接收及原发出位置执行。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("SELECT mom_mes.outsource_signed_return_dispatch_526(#{tenant}, #{factory}, #{transfer})::text")
	String dispatch(@Param("tenant") long tenant, @Param("factory") String factory, @Param("transfer") long transfer);

	/** 在原生发出与库存更新同事务登记新退回单和原正向实收的关联。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
	@Select(value = "SELECT mom_mes.record_outsource_signed_return_526(#{tenant}, #{factory}, #{transfer}, #{original})",
			affectData = true)
	boolean register(@Param("tenant") long tenant, @Param("factory") String factory, @Param("transfer") long transfer,
			@Param("original") long original);

	/** 为原报工找到仍在实际原发出库位的同件库存，用于锁定本次整件冲销。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("SELECT mom_mes.outsource_signed_return_reverse_stock_526(#{tenant}, #{factory}, #{report})")
	Long returnedStock(@Param("tenant") long tenant, @Param("factory") String factory, @Param("report") long report);

	/** 不占写锁预览原报工是否仍需按原路签回当前实物。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("SELECT mom_mes.outsource_signed_return_pending_526(#{tenant}, #{factory}, #{report})")
	boolean returnPending(@Param("tenant") long tenant, @Param("factory") String factory, @Param("report") long report);
}
