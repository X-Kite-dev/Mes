package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 组件装配的冻结槽位、实物占用及永久回执。所有调用均传入已核验的实际租户和工厂。
 */
@Mapper
@InterceptorIgnore(dataPermission = "true", tenantLine = "true")
public interface MesComponentAssemblyMapper {

	/** 检查装配目录及其实际报工、投料和撤料保护。 */
	@Select("SELECT mom_mes.assembly_slot_execution_ready_496()")
	Boolean ready();

	/** 旧库未安装第496节时，不触碰后续装配账。 */
	@Select("SELECT to_regprocedure('mom_mes.assembly_slot_execution_ready_496()') IS NOT NULL")
	boolean installed();

	/** 以原派工索引取得一个正式装卸原件，供只读入口定位原总成。 */
	@Select("""
		SELECT o.parent_serial FROM mom_mes.mes_assembly_slot_operation_496 o
		WHERE (o.tenant_id,o.factory_code,o.arrange_id)=(#{tenant},#{factory},#{arrange})
		ORDER BY o.parent_serial,o.id LIMIT 1
		""")
	String historyParent(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("arrange") long arrange);

	/** 开工前已真实交接且仍未安装的子件，也属于目标派工的原装配履历。 */
	@Select("""
		SELECT o.parent_serial FROM mom_mes.mes_assembly_subassembly_origin_497 o
		WHERE (o.tenant_id,o.factory_code,o.arrange_id)=(#{tenant},#{factory},#{arrange}) AND o.status='POSTED'
		ORDER BY o.parent_serial,o.slot_code,o.id LIMIT 1
		""")
	String handoverHistoryParent(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("arrange") long arrange);

	/** 用已批准的真实逐件返工原件判断是否应进入装配区域，不组装组件清单。 */
	@Select("""
		SELECT mom_mes.assembly_rework_origin_498(#{tenant},#{factory},#{arrange}) IS NOT NULL
		""")
	boolean hasReworkOrigin(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("arrange") long arrange);

	/** 返工原报工保留原总成，原件后续纠正也不改写历史行。 */
	@Select("""
		SELECT r.parent_serial FROM mom_mes.mes_assembly_rework_report_498 r
		WHERE (r.tenant_id,r.factory_code,r.arrange_id)=(#{tenant},#{factory},#{arrange})
		ORDER BY r.report_id DESC LIMIT 1
		""")
	String reworkHistoryParent(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("arrange") long arrange);

	/** 已登记的原换件准备，包括已取消的永久回执，属于本派工履历。 */
	@Select("""
		SELECT r.parent_serial FROM mom_mes.mes_assembly_rework_swap_499 r
		WHERE (r.tenant_id,r.factory_code,r.arrange_id)=(#{tenant},#{factory},#{arrange})
		ORDER BY r.id DESC LIMIT 1
		""")
	String swapHistoryParent(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("arrange") long arrange);

	/** 旧数据库允许继续查询普通装配，已部署时使用逐件返工的原件证据。 */
	@Select("SELECT to_regprocedure('mom_mes.assembly_rework_ready_498()') IS NOT NULL")
	boolean reworkInstalled();

	/** 读取本派工确有正式逐件审批的装配原件、在位组件及返工原报工。 */
	@Select("""
		SELECT mom_mes.assembly_rework_workbench_498(#{tenant},#{factory},#{arrange},#{parent})::text
		""")
	String reworkWorkbench(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("arrange") long arrange, @Param("parent") String parent);

	/** 正式扫码报工前取得现场可处理的阻断原因，落账时由实际移交触发器再次核对。 */
	@Select("""
		SELECT mom_mes.assembly_rework_workbench_498(#{tenant},#{factory},#{arrange},#{parent})->>'retentionIssue'
		""")
	String reworkRetentionIssue(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("arrange") long arrange, @Param("parent") String parent);

	/** 按原派工和总成读槽位现状；总成未选择时只读冻结配置。 */
	@Select("""
		SELECT mom_mes.assembly_slot_state_496(#{tenant},#{factory},#{arrange},#{parent})::text
		""")
	String state(@Param("tenant") long tenant, @Param("factory") String factory, @Param("arrange") long arrange,
			@Param("parent") String parent);

	/** 按真实单件扫码查符合当前槽位的原签收及投料。 */
	@Select("""
		SELECT mom_mes.assembly_slot_candidates_496(#{tenant},#{factory},#{arrange},#{parent},#{slot},#{serial})::text
		""")
	String candidates(@Param("tenant") long tenant, @Param("factory") String factory, @Param("arrange") long arrange,
			@Param("parent") String parent, @Param("slot") String slot, @Param("serial") String serial);

	/** 按操作人和原号读取本人永久回执，未登记时返回空。 */
	@Select("""
		SELECT mom_mes.assembly_slot_read_496(#{tenant},#{factory},#{actor},CAST(#{request} AS uuid))::text
		""")
	String receipt(@Param("tenant") long tenant, @Param("factory") String factory, @Param("actor") long actor,
			@Param("request") String request);

	/** 同一原号由数据库核完整命令，拆装和更换只在一个事务内落账。 */
	@Select("""
		SELECT mom_mes.assembly_slot_execute_496(#{tenant},#{factory},#{actor},#{account},#{operation},
		    CAST(#{request} AS uuid),#{arrange},#{parent},#{action},#{slot},#{feed},#{serial},#{previous},#{reason})::text
		""")
	String execute(@Param("tenant") long tenant, @Param("factory") String factory, @Param("actor") long actor,
			@Param("account") String account, @Param("operation") long operation, @Param("request") String request,
			@Param("arrange") long arrange, @Param("parent") String parent, @Param("action") String action,
			@Param("slot") String slot, @Param("feed") Long feed, @Param("serial") String serial,
			@Param("previous") Long previous, @Param("reason") String reason);

	/** 按总成或组件规范码取本工厂的装卸更换历史。 */
	@Select("""
		SELECT mom_mes.assembly_slot_trace_496(#{tenant},#{factory},#{serial},#{direction},#{before})::text
		""")
	String trace(@Param("tenant") long tenant, @Param("factory") String factory, @Param("serial") String serial,
			@Param("direction") String direction, @Param("before") Long before);

	/** 在原装配行中回读后续同件返工留用状态，沿用原安装列表及分页边界。 */
	@Select("""
		SELECT mom_mes.assembly_rework_trace_498(#{tenant},#{factory},#{serial},#{direction},#{before})::text
		""")
	String traceWithRework(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("serial") String serial, @Param("direction") String direction, @Param("before") Long before);

	/** 已升级的库提供多级装配和原单回读，旧库继续使用已有履历。 */
	@Select("SELECT to_regprocedure('mom_mes.assembly_genealogy_ready_504()') IS NOT NULL")
	Boolean genealogyInstalled();

	/** 验证本节查询及在位关系保护。 */
	@Select("SELECT mom_mes.assembly_genealogy_ready_504()")
	Boolean genealogyReady();

	/** 沿真实在位关系或指定原报工读取一层物理装配关系。 */
	@Select("""
		SELECT mom_mes.assembly_genealogy_level_504(#{tenant},#{factory},#{serial},#{direction},
		    #{report},#{before},#{viaInstallation})::text
		""")
	String genealogy(@Param("tenant") long tenant, @Param("factory") String factory, @Param("serial") String serial,
			@Param("direction") String direction, @Param("report") Long report, @Param("before") Long before,
			@Param("viaInstallation") Long viaInstallation);

	/** 以实际安装主键读取原安装、结束动作、退回和报工逐料凭证。 */
	@Select("""
		SELECT mom_mes.assembly_genealogy_evidence_504(#{tenant},#{factory},#{installation},#{beforeReport})::text
		""")
	String genealogyEvidence(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("installation") long installation, @Param("beforeReport") Long beforeReport);

	/** 在实际报工已保存但投料尚未耗用时，登记本报告应耗的当前有效槽位。 */
	@Select("""
		SELECT cardinality(mom_mes.assembly_slot_bind_report_496(#{tenant},#{factory},#{arrange},#{parent},#{report})) > 0
		""")
	Boolean bindReport(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("arrange") long arrange, @Param("parent") String parent, @Param("report") long report);

	/** 读取当前报告的指定来源，多条槽位必须分别耗用对应的原件。 */
	@Select("SELECT feed_id FROM mom_mes.assembly_slot_report_feeds_496(#{tenant},#{factory},#{report})")
	List<Long> reportFeeds(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("report") long report);

	/** 读本派工已安装的来源，普通分配不占用其他总成的组件。 */
	@Select("SELECT feed_id FROM mom_mes.assembly_slot_reserved_feeds_496(#{tenant},#{factory},#{arrange})")
	List<Long> reservedFeeds(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("arrange") long arrange);
}
