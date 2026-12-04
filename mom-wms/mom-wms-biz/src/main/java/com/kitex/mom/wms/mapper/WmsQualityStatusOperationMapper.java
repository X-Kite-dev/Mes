package com.kitex.mom.wms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.common.data.datascope.MomBaseMapper;
import com.kitex.mom.wms.entity.WmsQualityStatusOperationEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 质量库存操作账及当前业务事务的实物取证入口。 */
@Mapper
public interface WmsQualityStatusOperationMapper extends MomBaseMapper<WmsQualityStatusOperationEntity> {

	/** 旧库未安装质量处置取证时沿原处置入口。 */
	@Select("SELECT to_regprocedure('mom_wms.quality_return_stock_capture_ready_482()') IS NOT NULL")
	boolean qualityReturnCaptureInstalled();

	/** 核当前数据库的质量库存取证与不可变凭证保护。 */
	@Select("SELECT mom_wms.quality_return_stock_capture_ready_482()")
	boolean qualityReturnCaptureReady();

	/** 由已核的质量操作账与实际组织启动本事务库存取证。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
	@Select(value = """
			SELECT mom_wms.begin_quality_return_stock_capture_482(#{operationId},#{tenantId},#{factoryCode})
			""", affectData = true)
	boolean beginQualityReturnCapture(@Param("operationId") Long operationId, @Param("tenantId") Long tenantId,
			@Param("factoryCode") String factoryCode);

	/** 同事务从数据库核完实际库存改动与已过账拆分明细，关闭取证。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
	@Select(value = """
			SELECT mom_wms.finish_quality_return_stock_capture_482(#{operationId},#{tenantId},#{factoryCode})
			""", affectData = true)
	boolean finishQualityReturnCapture(@Param("operationId") Long operationId, @Param("tenantId") Long tenantId,
			@Param("factoryCode") String factoryCode);
}
