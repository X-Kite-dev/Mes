package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 执行返工旧件的原件核对和一次性接收，调用方提供已验权的组织和人员。
 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface MesRemovedComponentReceiptMapper {

	/** 识别增量尚未安装的旧库，已有装配操作仍沿前一版本运行。 */
	@Select("SELECT to_regprocedure('mom_mes.assembly_removed_component_ready_500()') IS NOT NULL")
	boolean installed();

	/** 按实际组织和实扫双码查唯一已换下旧件及收件结果。 */
	@Select("SELECT mom_mes.assembly_removed_component_preview_500(#{tenant},#{factory},#{label},#{serial})::text")
	String preview(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("label") String label, @Param("serial") String serial);

	/** 锁原换件并登记同一件实物，原号重试回读原收件，不产生第二份凭证。 */
	@Select(value = """
			SELECT mom_mes.assembly_removed_component_receive_500(#{tenant},#{factory},#{actor},#{account},
			    #{swap},#{label},#{serial})::text
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String receive(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("actor") long actor, @Param("account") String account, @Param("swap") long swap,
			@Param("label") String label, @Param("serial") String serial);

	/** 在原返工换件工作台补充同一派工的已收件人和接收时间。 */
	@Select("SELECT mom_mes.assembly_removed_component_workbench_500(#{tenant},#{factory},#{arrange},#{parent})::text")
	String workbench(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("arrange") long arrange, @Param("parent") String parent);

	/** 旧服务或数据库可继续查询第500节收件，不提前显示质量办理。 */
	@Select("SELECT to_regprocedure('mom_mes.assembly_removed_component_quality_ready_501()') IS NOT NULL")
	boolean qualityInstalled();

	/** 按双码回读原收件、NCR及已生效的物理处置。 */
	@Select("SELECT mom_mes.removed_component_quality_preview_501(#{tenant},#{factory},#{label},#{serial})::text")
	String qualityPreview(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("label") String label, @Param("serial") String serial);

	/** 按已提交原收件取得同一MES隔离案件，整件库存、流水及案件在同一事务。 */
	@Select(value = """
			SELECT mom_mes.open_removed_component_case_501(#{tenant},#{factory},#{actor},#{account},
			    #{swap},#{label},#{serial},#{caseId},#{stockId},#{flowId})
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	Long openQuality(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("actor") long actor, @Param("account") String account, @Param("swap") long swap,
			@Param("label") String label, @Param("serial") String serial,
			@Param("caseId") long caseId, @Param("stockId") long stockId, @Param("flowId") long flowId);

	/** 重新验证隔离的实际收件、原流水及处置守恒，返回原换件主键。 */
	@Select("SELECT mom_mes.removed_component_case_swap_501(#{tenant},#{factory},#{caseId})")
	Long caseSwap(@Param("tenant") long tenant, @Param("factory") String factory, @Param("caseId") long caseId);

	/** 只在MES实际扣减的事务中写原库存出流及放行库存入流。 */
	@Select(value = """
			SELECT mom_mes.removed_component_disposition_flows_501(#{tenant},#{factory},#{receipt},#{outFlow},#{inFlow})
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	boolean dispositionFlows(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("receipt") long receipt, @Param("outFlow") long outFlow, @Param("inFlow") long inFlow);

	/** 生产端沿同一换件显示原质量案号和实际处置回执。 */
	@Select("SELECT mom_mes.removed_component_quality_workbench_501(#{tenant},#{factory},#{arrange},#{parent})::text")
	String qualityWorkbench(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("arrange") long arrange, @Param("parent") String parent);

}
