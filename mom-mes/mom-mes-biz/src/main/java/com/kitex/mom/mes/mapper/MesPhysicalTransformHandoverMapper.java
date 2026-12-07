package com.kitex.mom.mes.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 在 MES 域调用正式交仓函数，由数据库同一事务核预约、原库存与 WMS 通知。 */
@Mapper
public interface MesPhysicalTransformHandoverMapper {

	/** 旧环境先探测函数再调用，避免因可选章节缺失而让其他追溯入口失败。 */
	@Select("""
			SELECT to_regprocedure('mom_mes.physical_transform_handover_ready_469()') IS NOT NULL
			   AND to_regprocedure('mom_mes.prepare_physical_transform_handover_469(bigint,text,text,bigint,text,bigint,text)') IS NOT NULL
			   AND to_regprocedure('mom_mes.read_physical_transform_handover_469(bigint,text,text)') IS NOT NULL
			   AND to_regprocedure('mom_mes.list_physical_transform_handovers_469(bigint,text,bigint)') IS NOT NULL
			   AND to_regprocedure('mom_mes.release_physical_transform_handover_469(bigint,text,text,bigint,text,text)') IS NOT NULL
			""")
	boolean installed();

	/** 核对当前库交仓所需来源、状态及并发保护。 */
	@Select("SELECT mom_mes.physical_transform_handover_ready_469()")
	Boolean ready();

	/** 旧库能继续回读原实收，只有实际安装再次交仓接口的库才核新能力。 */
	@Select("SELECT to_regprocedure('mom_mes.physical_transform_reentry_ready_472()') IS NOT NULL")
	boolean reentryInstalled();

	/** 判断再次交仓所需真实库存与原件串联保护是否部署。 */
	@Select("SELECT mom_mes.physical_transform_reentry_ready_472()")
	Boolean reentryReady();

	/** 兼容只部署直接合格产出交仓的环境，旧库缺函数时只关闭新增放行库存入口。 */
	@Select("SELECT to_regprocedure('mom_mes.physical_transform_ng_handover_ready_485()') IS NOT NULL")
	boolean ngReleaseInstalled();

	/** 判断放行生效、原来源验证与交仓双边保护是否一起部署。 */
	@Select("SELECT mom_mes.physical_transform_ng_handover_ready_485()")
	Boolean ngReleaseReady();

	/** 仅检查联产交仓目录是否部署，旧库无需执行未知函数。 */
	@Select("SELECT to_regprocedure('mom_mes.physical_transform_coproduct_handover_ready_488()') IS NOT NULL")
	boolean jointOutputInstalled();

	/** 从正式数据库检查联产来源、仓库原生单位实收及红冲守卫。 */
	@Select("SELECT mom_mes.physical_transform_coproduct_handover_ready_488()")
	Boolean jointOutputReady();

	/** 兼容可以用旧方式交仓的环境，避免调用尚未安装的后继产物目录校验。 */
	@Select("SELECT to_regprocedure('mom_mes.physical_transform_descendant_handover_ready_492()') IS NOT NULL")
	boolean descendantInstalled();

	/** 同时核对原放行投入、后继出生库存和 WMS 的正式双边过账目录。 */
	@Select("SELECT mom_mes.physical_transform_descendant_handover_ready_492()")
	Boolean descendantReady();

	/** 仅在 V4 第 491 节目录齐全时使用余量预览。 */
	@Select("""
			SELECT to_regprocedure('mom_mes.physical_transform_release_remainder_ready_491()') IS NOT NULL
			   AND to_regprocedure('mom_mes.read_transform_release_remainder_preview_491(bigint,text,bigint)') IS NOT NULL
			   AND to_regprocedure('mom_mes.prepare_physical_transform_handover_remainder_491(bigint,text,text,bigint,text,bigint,text,text)') IS NOT NULL
			""")
	boolean remainderInstalled();

	/** 核对余量来源、交仓和双边红冲依赖。 */
	@Select("SELECT mom_mes.physical_transform_release_remainder_ready_491()")
	Boolean remainderReady();

	/** 只读核对当前余量与实际供撤来源。 */
	@Select("SELECT mom_mes.read_transform_release_remainder_preview_491(#{tenant}, #{factory}, #{stockId})::text")
	String remainderPreview(@Param("tenant") long tenant, @Param("factory") String factory, @Param("stockId") long stockId);

	/** 第 505 节部署和运行角色授权完成后才提供核对入口。 */
	@Select("""
			SELECT COALESCE(has_function_privilege(
				to_regprocedure('mom_mes.read_transform_supply_reconciliation_505(bigint,text,bigint)'), 'EXECUTE'
			), false)
			""")
	boolean supplyReconciliationInstalled();

	/** 只读查询通过原供撤核验的历史多来源库存凭证。 */
	@Select("SELECT mom_mes.read_transform_supply_reconciliation_505(#{tenant}, #{factory}, #{stockId})::text")
	String supplyReconciliation(@Param("tenant") long tenant, @Param("factory") String factory, @Param("stockId") long stockId);

	/** 同时核对第 528 节两个查询入口已安装并授权，兼容原第 505 节的服务端。 */
	@Select("""
			SELECT COALESCE(has_function_privilege(
				to_regprocedure('mom_mes.read_transform_supply_reconciliation_528(bigint,text,bigint)'), 'EXECUTE'
			), false) AND COALESCE(has_function_privilege(
				to_regprocedure('mom_mes.transform_supply_reconciliation_available_528(bigint,text,bigint)'), 'EXECUTE'
			), false)
			""")
	boolean attributedSupplyReconciliationInstalled();

	/** 只为当前工厂已有原供料的放行库存显示核对入口。 */
	@Select("SELECT mom_mes.transform_supply_reconciliation_available_528(#{tenant}, #{factory}, #{stockId})")
	boolean attributedSupplyAvailable(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("stockId") long stockId);

	/** 按当前实际组织同时读取原供撤、已证实耗和历史待核数量。 */
	@Select("SELECT mom_mes.read_transform_supply_reconciliation_528(#{tenant}, #{factory}, #{stockId})::text")
	String attributedSupplyReconciliation(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("stockId") long stockId);

	/** 只有余量摘要与正式事务内的库存来源一致，才能按原号占用。 */
	@Select(value = """
			SELECT mom_mes.prepare_physical_transform_handover_remainder_491(
			  #{tenant}, #{factory}, #{requestId}, #{stockId}, #{warehouse}, #{actorId}, #{actorCode}, #{fingerprint}
			)::text
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String prepareRemainder(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("requestId") String requestId, @Param("stockId") long stockId, @Param("warehouse") String warehouse,
			@Param("actorId") long actorId, @Param("actorCode") String actorCode, @Param("fingerprint") String fingerprint);

	/** 同组织同号持久准备，原号不同正文由数据库拒绝。 */
	@Select(value = """
			SELECT mom_mes.prepare_physical_transform_handover_469(
			  #{tenant}, #{factory}, #{requestId}, #{stockId}, #{warehouse}, #{actorId}, #{actorCode}
			)::text
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String prepare(@Param("tenant") long tenant, @Param("factory") String factory, @Param("requestId") String requestId,
			@Param("stockId") long stockId, @Param("warehouse") String warehouse, @Param("actorId") long actorId,
			@Param("actorCode") String actorCode);

	/** 按实际组织和原号回读已提交的预约及通知结果。 */
	@Select("SELECT mom_mes.read_physical_transform_handover_469(#{tenant}, #{factory}, #{requestId})::text")
	String read(@Param("tenant") long tenant, @Param("factory") String factory, @Param("requestId") String requestId);

	/** 按原实际库存行回看最近的交仓原号。 */
	@Select("SELECT mom_mes.list_physical_transform_handovers_469(#{tenant}, #{factory}, #{stockId})::text")
	String history(@Param("tenant") long tenant, @Param("factory") String factory, @Param("stockId") long stockId);

	/** 原有读接口继续兼容尚未升级分收关闭目录的工厂。 */
	@Select("""
			SELECT to_regprocedure('mom_mes.read_physical_transform_handover_534(bigint,text,text)') IS NOT NULL
			   AND to_regprocedure('mom_mes.list_physical_transform_handovers_534(bigint,text,bigint)') IS NOT NULL
			""")
	boolean splitClosureProjectionInstalled();

	/** 从实际原通知与 MES 原预约同时读取分收关单及解占回证。 */
	@Select("SELECT mom_mes.read_physical_transform_handover_534(#{tenant}, #{factory}, #{requestId})::text")
	String readWithSplitClosure(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("requestId") String requestId);

	/** 保持原库存的历史顺序，已关闭原分收回证可继续查询。 */
	@Select("SELECT mom_mes.list_physical_transform_handovers_534(#{tenant}, #{factory}, #{stockId})::text")
	String historyWithSplitClosure(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("stockId") long stockId);

	/** 原申请人按原号核仓库尚未实收后释放，保留实际原单。 */
	@Select(value = """
			SELECT mom_mes.release_physical_transform_handover_469(
			  #{tenant}, #{factory}, #{requestId}, #{actorId}, #{actorCode}, #{reason}
			)::text
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String release(@Param("tenant") long tenant, @Param("factory") String factory, @Param("requestId") String requestId,
			@Param("actorId") long actorId, @Param("actorCode") String actorCode, @Param("reason") String reason);
}
