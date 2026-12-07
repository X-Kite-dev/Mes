package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;

/** 按实际组织识别拆板产出的子板，并读取可用于续站的原生产和库存凭证。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface MesPanelChildContinuationMapper {
	String SOURCE_PROJECTION = """
			SELECT s.output_id, s.source_report_id, s.task_code, s.predecessor_code, s.material_code, s.unit,
			    s.position_code, s.stock_id, s.birth_flow_id, s.active_report_id, s.block_reason,
			    r.task_code AS active_task_code, r.produce_task_code AS active_produce_task_code,
			""";

	String SOURCE_REPORT_JOIN = """
			LEFT JOIN mom_mes.mes_task_report r ON (r.id,r.tenant_id,r.factory_code)
			    = (s.active_report_id,#{tenant},#{factory})
			""";

	/** 允许未安装拆板功能的环境继续办理普通报工。 */
	@Select("SELECT to_regclass('mom_mes.mes_physical_transform_output') IS NOT NULL")
	boolean hasPhysicalOutput();

	/** 识别已安装拆板功能、尚未安装续站账的环境，便于在扫码时提示确切原因。 */
	@Select("""
			SELECT to_regprocedure('mom_mes.read_panel_child_continuation_509(bigint,text,bigint)') IS NOT NULL
			""")
	boolean hasContinuation();

	/** 跨物料来源要求实际冻结联产规格及接收凭证已安装。 */
	@Select("SELECT to_regprocedure('mom_mes.panel_child_cross_material_511(bigint,text,bigint,bigint)') IS NOT NULL")
	boolean hasCrossMaterial();

	/** 用原拆板执行识别子板 SN，来源不可用时也不能把已拆子板当成新的首站标识。 */
	@Select("""
			<script>
			SELECT o.id AS output_id, o.identifier
			FROM mom_mes.mes_physical_transform_output o
			JOIN mom_mes.mes_physical_transform_execution e
			    ON (e.id, e.tenant_id, e.factory_code) = (o.execution_id, o.tenant_id, o.factory_code)
			WHERE (o.tenant_id, o.factory_code) = (#{tenant}, #{factory})
			  AND o.object_type = 'SN' AND e.operation_type = 'DEPANEL' AND o.del_flag = '0'
			  AND o.identifier IN
			  <foreach collection="identifiers" item="code" open="(" separator="," close=")">
			    #{code}
			  </foreach>
			</script>
			""")
	List<ChildKey> childKeys(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("identifiers") Collection<String> identifiers);

	/** 从原拆板命令读取该输出的原工序报工、新报工占用以及当前可用库存。 */
	@Select(SOURCE_PROJECTION + """
			    false AS cross_material
			FROM mom_mes.read_panel_child_continuation_509(#{tenant}, CAST(#{factory} AS text), #{output}) s
			""" + SOURCE_REPORT_JOIN)
	Source source(@Param("tenant") long tenant, @Param("factory") String factory, @Param("output") long output);

	/** 新版本只用原联产工程证据认定跨物料子件，并读已接收的原工单及首节点。 */
	@Select(SOURCE_PROJECTION + """
			    mom_mes.panel_child_cross_material_511(#{tenant}, CAST(#{factory} AS text), #{output}, s.source_report_id)
			        IS NOT NULL AS cross_material
			FROM mom_mes.read_panel_child_continuation_509(#{tenant}, CAST(#{factory} AS text), #{output}) s
			""" + SOURCE_REPORT_JOIN)
	Source sourceWithCrossMaterial(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("output") long output);

	/** 在正式报工事务内扣减原子板库存并登记原流水 ID。 */
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	@Select("""
			SELECT mom_mes.consume_panel_child_509(#{tenant}, CAST(#{factory} AS text), #{report}, #{output}, #{stock},
			    #{flow}, CAST(#{actor} AS text))
			""")
	boolean consume(@Param("tenant") long tenant, @Param("factory") String factory, @Param("report") long report,
			@Param("output") long output, @Param("stock") long stock, @Param("flow") long flow,
			@Param("actor") String actor);

	/** 仅原子板首道报工冲销需要恢复其专有原库存。 */
	@Select("""
			SELECT EXISTS (
			    SELECT 1 FROM mom_mes.mes_panel_child_pass_509 p
			    WHERE (p.tenant_id,p.factory_code,p.report_id) = (#{tenant},#{factory},#{report})
			      AND p.restore_flow_id IS NULL
			)
			""")
	boolean hasActivePass(@Param("tenant") long tenant, @Param("factory") String factory, @Param("report") long report);

	/** 沿异岗审核的原报告范围恢复原子板库存，提交时复核本次批准履历。 */
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	@Select("""
			SELECT mom_mes.restore_panel_child_509(#{tenant}, CAST(#{factory} AS text), #{report}, #{reverse},
			    CAST(#{childRequest} AS text), #{flow}, #{reviewer}, CAST(#{account} AS text))
			""")
	boolean restore(@Param("tenant") long tenant, @Param("factory") String factory, @Param("report") long report,
			@Param("reverse") long reverse, @Param("childRequest") String childRequest, @Param("flow") long flow,
			@Param("reviewer") long reviewer, @Param("account") String account);

	/**
	 * 同厂规范 SN 的永久输出身份。
	 * @param outputId 原拆板输出行 ID
	 * @param identifier 原拆板生成的规范子板码
	 */
	record ChildKey(long outputId, String identifier) {
	}

	/**
	 * 已证明的子板出生来源及续站状态。已知子板遇到库存不可用时仍返回其原工单。
	 * @param outputId 原拆板输出行 ID
	 * @param sourceReportId 实际产生该板位投入的原工序报工 ID
	 * @param taskCode 原生产工单编码
	 * @param predecessorCode 原报工所属实际工序任务编码
	 * @param materialCode 子板自己的冻结物料编码
	 * @param unit 子板自己的原生计量单位
	 * @param positionCode 母板实际板位编码
	 * @param stockId 子板可用库存行 ID
	 * @param birthFlowId 上述库存的真实出生流水 ID
	 * @param activeReportId 未冲销的首道续站报工 ID，未续站时为空
	 * @param blockReason 当前无法办理首道续站时的原因，可办理时为空
	 * @param activeTaskCode 已接收该子板的原工单编码，未接收时为空
	 * @param activeProduceTaskCode 首次使用子板的实际工序任务编码，未接收时为空
	 * @param crossMaterial 原母板与经工程证明的子板是否为不同物料
	 */
	record Source(long outputId, Long sourceReportId, String taskCode, String predecessorCode, String materialCode,
			String unit, String positionCode, Long stockId, Long birthFlowId, Long activeReportId, String blockReason,
			String activeTaskCode, String activeProduceTaskCode, boolean crossMaterial) {
	}
}
