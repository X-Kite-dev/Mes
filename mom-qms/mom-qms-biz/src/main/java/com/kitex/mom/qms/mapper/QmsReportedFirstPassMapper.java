package com.kitex.mom.qms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;

/** 读取正式首判总体函数，全部来源由函数按显式组织及原单精确核对。 */
@Mapper
public interface QmsReportedFirstPassMapper {

	/** 判断当前库可否执行正式取证函数，未安装或缺少授权均不返回空总体。 */
	@Select("""
			SELECT COALESCE(has_function_privilege(to_regprocedure(
				'mom_qms.reported_first_pass_scope_540(bigint,text,text,text,timestamp,timestamp)'), 'EXECUTE'), FALSE)
			""")
	@Options(useCache = false)
	boolean available();

	/**
	 * @return 逐件扩展尚未安装时为空，已安装时返回原统计岗位数据库角色的执行权限
	 */
	@Select("""
			SELECT has_function_privilege(to_regprocedure(
				'mom_qms.reported_first_pass_scope_544(bigint,text,text,text,timestamp,timestamp)'), 'EXECUTE')
			""")
	@Options(useCache = false)
	Boolean pieceScopeAvailable();

	/**
	 * @return 班次产线归属未安装时为空，已安装时返回原统计岗位数据库角色的执行权限
	 */
	@Select("""
			SELECT has_function_privilege(to_regprocedure(
				'mom_qms.reported_first_pass_scope_545(bigint,text,text,text,timestamp,timestamp)'), 'EXECUTE')
			""")
	@Options(useCache = false)
	Boolean dimensionScopeAvailable();

	/** @return 当前库的物料首判范围可读时为真，未安装或缺少授权时为假。 */
	@Select("""
			SELECT COALESCE(has_function_privilege(to_regprocedure(
				'mom_qms.reported_first_pass_product_scope_546(bigint,text,text,text,timestamp,timestamp)'), 'EXECUTE'), FALSE)
			""")
	@Options(useCache = false)
	boolean productScopeAvailable();

	/**
	 * @param tenant 当前认证租户主键
	 * @param factory 实际授权工厂
	 * @param orderCode 原工单编码
	 * @param routeNodeCode 原冻结稳定节点编码
	 * @param from 半开区间起始报工时间
	 * @param to 半开区间终止报工时间
	 * @return 完整范围及原报工行 JSON，无合法原工单范围时为空
	 */
	@Select("""
			SELECT mom_qms.reported_first_pass_scope_540(#{tenant}, #{factory}, #{orderCode}, #{routeNodeCode},
				CAST(#{from} AS timestamp), CAST(#{to} AS timestamp))::text
			""")
	@Options(useCache = false)
	String scope(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("orderCode") String orderCode,
				@Param("routeNodeCode") String routeNodeCode, @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

	/**
	 * @param tenant 当前认证租户主键
	 * @param factory 实际授权工厂
	 * @param orderCode 原工单编码
	 * @param routeNodeCode 原冻结稳定节点编码
	 * @param from 半开区间起始报工时间
	 * @param to 半开区间终止报工时间
	 * @return 原报工范围及正式逐件首判，可用性和历史数量合同沿原统计入口
	 */
	@Select("""
			SELECT mom_qms.reported_first_pass_scope_544(#{tenant}, #{factory}, #{orderCode}, #{routeNodeCode},
				CAST(#{from} AS timestamp), CAST(#{to} AS timestamp))::text
			""")
	@Options(useCache = false)
	String pieceScope(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("orderCode") String orderCode,
				@Param("routeNodeCode") String routeNodeCode, @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

	/**
	 * @param tenant 当前认证租户主键
	 * @param factory 实际授权工厂
	 * @param orderCode 原工单编码
	 * @param routeNodeCode 原冻结稳定节点编码
	 * @param from 半开区间起始报工时间
	 * @param to 半开区间终止报工时间
	 * @return 经全范围核证后附带班次和产线的原行 JSON
	 */
	@Select("""
			SELECT mom_qms.reported_first_pass_scope_545(#{tenant}, #{factory}, #{orderCode}, #{routeNodeCode},
				CAST(#{from} AS timestamp), CAST(#{to} AS timestamp))::text
			""")
	@Options(useCache = false)
	String dimensionScope(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("orderCode") String orderCode,
				@Param("routeNodeCode") String routeNodeCode, @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

	/**
	 * @param tenant 当前认证租户主键
	 * @param factory 实际授权工厂
	 * @param productCode 原工单产品编码
	 * @param processCode 冻结主工序编码
	 * @param from 半开区间起始报工时间
	 * @param to 半开区间终止报工时间
	 * @return 同一快照内的工单节点、待核原单及查找边界
	 */
	@Select("""
			SELECT mom_qms.reported_first_pass_product_scope_546(#{tenant}, #{factory}, #{productCode}, #{processCode},
				CAST(#{from} AS timestamp), CAST(#{to} AS timestamp))::text
			""")
	@Options(useCache = false)
	String productScope(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("productCode") String productCode,
				@Param("processCode") String processCode, @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

	/** 后台只凭已认领任务的租户工厂读取完整总体，SQL 内逐源限定实际组织。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT mom_qms.reported_first_pass_product_scope_547(#{tenant}, #{factory}, #{productCode}, #{processCode},
				CAST(#{from} AS timestamp), CAST(#{to} AS timestamp))::text
			""")
	@Options(useCache = false, timeout = 140)
	String reportProductScope(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("productCode") String productCode,
				@Param("processCode") String processCode, @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);
}
