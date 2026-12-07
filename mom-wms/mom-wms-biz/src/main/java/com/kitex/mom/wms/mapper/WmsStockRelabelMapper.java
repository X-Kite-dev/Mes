package com.kitex.mom.wms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 按实际仓调用单件库存换码的正式数据库事务和只读查询。 */
@Mapper
public interface WmsStockRelabelMapper {

	/** 支持旧库保留原库存功能，探测时不解析未安装的方法。 */
	@Select("SELECT to_regprocedure('mom_wms.stock_relabel_ready_477()') IS NOT NULL")
	boolean installed();

	/** 正式目录和必要保护均有效时启用换码。 */
	@Select("SELECT mom_wms.stock_relabel_ready_477()")
	boolean ready();

	/** 精确读本仓选中的库存行和当前换码准入。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT mom_wms.preview_stock_relabel_477(#{tenant},#{factory},#{warehouse},#{stockId})::text
			""")
	String preview(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("warehouse") String warehouse,
			@Param("stockId") Long stockId);

	/** 权威函数在同一实际事务换码，永久同号重放返回保存的原凭证。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
	@Select(value = """
			SELECT mom_wms.apply_stock_relabel_477(#{tenant},#{factory},#{warehouse},#{stockId},#{oldBarcode},
			    #{newBarcode},#{reason},#{request},#{actor},#{account},#{eventId},#{targetStockId})::text
			""", affectData = true)
	String apply(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("warehouse") String warehouse,
			@Param("stockId") Long stockId, @Param("oldBarcode") String oldBarcode, @Param("newBarcode") String newBarcode,
			@Param("reason") String reason, @Param("request") String request, @Param("actor") Long actor,
			@Param("account") String account, @Param("eventId") Long eventId, @Param("targetStockId") Long targetStockId);

	/** 按当前实际仓和原操作号查已保存的正式回执。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("SELECT mom_wms.read_stock_relabel_477(#{tenant},#{factory},#{warehouse},#{request})::text")
	String read(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("warehouse") String warehouse,
			@Param("request") String request);

	/** 沿真实库存行或历史条码查询本仓换码凭证。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT mom_wms.history_stock_relabel_477(#{tenant},#{factory},#{warehouse},
			    #{stockId,jdbcType=BIGINT},#{barcode,jdbcType=VARCHAR})::text
			""")
	String history(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("warehouse") String warehouse,
			@Param("stockId") Long stockId, @Param("barcode") String barcode);

	/** 兼容尚未部署正式撤销的仓库环境。 */
	@Select("SELECT to_regprocedure('mom_wms.stock_relabel_reversal_ready_480()') IS NOT NULL")
	boolean reversalInstalled();

	/** 撤销凭证、库存约束与首次入库保护均生效时才允许新写。 */
	@Select("SELECT mom_wms.stock_relabel_reversal_ready_480()")
	boolean reversalReady();

	/** 按原换码凭证读取该仓的实际原件与可恢复条码。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT mom_wms.preview_stock_relabel_reversal_480(#{tenant},#{factory},#{warehouse},#{relabelId})::text
			""")
	String reversalPreview(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("warehouse") String warehouse, @Param("relabelId") Long relabelId);

	/** 从当前实物向前核对最近一条仍可撤销的换码事件。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT mom_wms.candidate_stock_relabel_reversal_480(#{tenant},#{factory},#{warehouse},#{stockId})::text
			""")
	String reversalCandidate(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("warehouse") String warehouse, @Param("stockId") Long stockId);

	/** 在同一实际事务登记或恢复已保存的一次原码复位。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
	@Select(value = """
			SELECT mom_wms.apply_stock_relabel_reversal_480(#{tenant},#{factory},#{warehouse},#{relabelId},#{stockId},
			    #{currentBarcode},#{restoreBarcode},#{reason},#{request},#{actor},#{account},#{eventId},#{targetStockId})::text
			""", affectData = true)
	String reversalApply(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("warehouse") String warehouse, @Param("relabelId") Long relabelId, @Param("stockId") Long stockId,
			@Param("currentBarcode") String currentBarcode, @Param("restoreBarcode") String restoreBarcode,
			@Param("reason") String reason, @Param("request") String request, @Param("actor") Long actor,
			@Param("account") String account, @Param("eventId") Long eventId, @Param("targetStockId") Long targetStockId);

	/** 从同一实际仓按原提交号或正向换码凭证读取正式撤销回执。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT mom_wms.read_stock_relabel_reversal_480(#{tenant},#{factory},#{warehouse},
			    #{request,jdbcType=VARCHAR},#{relabelId,jdbcType=BIGINT})::text
			""")
	String reversalRead(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("warehouse") String warehouse,
			@Param("request") String request, @Param("relabelId") Long relabelId);
}
