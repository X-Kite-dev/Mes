package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 按精确组织由数据库复核本张批返工草稿的实物接收和选定原报工份额。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface MesBatchReworkPlanMapper {
	/** 精确工单是否已工位点交，处于可办理批准补料的待开工阶段。 */
	@Select("""
			SELECT mom_mes.batch_rework_material_preparation_ready_575(#{tenant}, #{factory}, #{workOrderId})
			""")
	@Options(useCache = false)
	Boolean preparationReady(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("workOrderId") Long workOrderId);

	/**
	 * 返回当前接收状态。指定原动作时在本事务锁定此张工单，并要求仍对应同一份判退实物。
	 * @return 当前工单的接收回执摘要
	 */
	@Select("""
			SELECT CAST(mom_mes.batch_rework_plan_input_571(#{tenant}, #{factory}, #{workOrderId},
			    CAST(#{expectedAction} AS uuid)) AS text)
			""")
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String currentInput(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("workOrderId") Long workOrderId, @Param("expectedAction") String expectedAction);

	/**
	 * 从提交后不可更换的批准来源读取各原报工的可用范围。
	 * @return 按原报工汇总的正整数批准份额，单位同原质量批准
	 */
	@Select("""
			SELECT CAST(mom_mes.batch_rework_plan_sources_571(#{tenant}, #{factory}, #{workOrderId}) AS text)
			""")
	@Options(useCache = false)
	String approvedReports(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("workOrderId") Long workOrderId);
}
