package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

/**
 * 生产工序任务单
 *
 * @author kitex
 * @since 2025-05-06
 */
@Mapper
public interface MesProduceTaskMapper extends BaseMapper<MesProduceTaskEntity> {

	/**
	 * 从实际工厂查工单身份。包含删除历史，以识别一号多单。
	 *
	 * @param tenantId 实际租户
	 * @param factoryCode 已授权工厂
	 * @param id 精确主键，未指定时按原工单编号查找
	 * @param code 精确工单编号
	 * @return 最多两条，超过一条时调用方拒绝歧义
	 */
	@Select("""
			<script>
			SELECT id, code, NULL::text AS task_code, del_flag
			FROM mom_mes.mes_task
			WHERE tenant_id = #{tenantId} AND factory_code = #{factoryCode}
			<choose>
				<when test="id != null">AND id = #{id}</when>
				<otherwise>AND code = #{code}</otherwise>
			</choose>
			ORDER BY id
			LIMIT 2
			</script>
			""")
	List<OriginalReference> selectOriginalOrders(@Param("tenantId") Long tenantId, @Param("factoryCode") String factoryCode,
			@Param("id") Long id, @Param("code") String code);

	/**
	 * 从实际工厂查工序任务身份。编码查询可进一步限于已确认的工单。
	 *
	 * @param tenantId 实际租户
	 * @param factoryCode 已授权工厂
	 * @param id 精确主键，未指定时按原工序任务编号查找
	 * @param code 精确工序任务编号
	 * @param taskCode 已确认的工单编号，可空
	 * @return 最多两条原身份，保留删除标记以识别旧号复用
	 */
	@Select("""
			<script>
			SELECT id, code, task_code, del_flag
			FROM mom_mes.mes_produce_task
			WHERE tenant_id = #{tenantId} AND factory_code = #{factoryCode}
			<choose>
				<when test="id != null">AND id = #{id}</when>
				<otherwise>AND code = #{code}</otherwise>
			</choose>
			<if test="taskCode != null">
				AND task_code = #{taskCode}
			</if>
			ORDER BY id
			LIMIT 2
			</script>
			""")
	List<OriginalReference> selectOriginalOperations(@Param("tenantId") Long tenantId, @Param("factoryCode") String factoryCode,
			@Param("id") Long id, @Param("code") String code, @Param("taskCode") String taskCode);

	/**
	 * @param id 原单主键
	 * @param code 原单编号
	 * @param taskCode 工序任务记录的生产工单号，查询工单自身时为空
	 * @param delFlag 软删除标记，0 对应有效记录
	 */
	record OriginalReference(Long id, String code, String taskCode, String delFlag) {
	}

	/**
	 * 统计本页各工单号在当前组织内的真实身份数量，包含软删除历史，防止合并同号工单的进度。
	 *
	 * @param tenantId 已授权租户
	 * @param factoryCode 已授权工厂
	 * @param codes 本页非空工单号集合
	 * @return 各工单号及其原单条数
	 */
	@Select("""
			<script>
			SELECT code, count(*) AS total
			FROM mom_mes.mes_task
			WHERE tenant_id = #{tenantId} AND factory_code = #{factoryCode}
				AND code IN
				<foreach collection="codes" item="code" open="(" close=")" separator=",">#{code}</foreach>
			GROUP BY code
			</script>
			""")
	List<OrderReferenceCount> countOriginalOrderCodes(@Param("tenantId") Long tenantId,
			@Param("factoryCode") String factoryCode, @Param("codes") Collection<String> codes);

	/**
	 * @param code 完整工单编号
	 * @param total 同组织同号的原单条数，包含历史删除行
	 */
	record OrderReferenceCount(String code, long total) {
	}

	/**
	 * 读取选中建单范围的工序报工净量。数量口径覆盖完整报工履历，GOOD须与当前工序累计一致。
	 * 原直报不良以原报工和已正式过账的逆向为准，兼容旧工序不良累计未写入的零值。
	 *
	 * @param tenantId 当前已授权租户
	 * @param factoryCode 当前已授权工厂
	 * @param from 工序任务建单开始时刻
	 * @param to 工序任务建单结束时刻
	 * @param endExclusive 结束时刻是否排除
	 * @return 按实际工序任务返回的原单位证据和累计快照
	 */
	@Select("""
			<script>
			WITH operations AS (
				SELECT p.id, p.tenant_id, p.factory_code, p.task_code, p.code, p.route_code, p.route_name,
					p.source_route_node_code, p.mat_code, p.process_route_id, p.process_route_code,
					p.complete_num, p.un_pass_num
				FROM mom_mes.mes_produce_task p
				WHERE (p.tenant_id, p.factory_code, p.del_flag) = (#{tenantId}, #{factoryCode}, '0')
					AND p.create_time >= #{from}
					<choose>
						<when test="endExclusive">AND p.create_time &lt; #{to}</when>
						<otherwise>AND p.create_time &lt;= #{to}</otherwise>
					</choose>
			), keys AS (
				SELECT DISTINCT tenant_id, factory_code, task_code, code FROM operations
			), sources AS (
				SELECT r.task_code, r.produce_task_code, r.mat_code, r.report_unit, r.del_flag, 'GOOD' AS kind,
					CASE
						WHEN r.status = 'EFFECTIVE' AND r.execution_kind = 'NORMAL'
							AND r.effective_report_num > 0 AND r.corrected_report_num >= 0
							AND r.effective_report_num + r.corrected_report_num = r.report_num THEN r.effective_report_num
						WHEN r.status = 'REVERSED' AND r.execution_kind = 'NORMAL'
							AND r.effective_report_num = 0 AND r.corrected_report_num = r.report_num AND r.report_num > 0
							AND EXISTS (
								SELECT 1 FROM mom_mes.mes_report_reverse_scope x
								JOIN mom_mes.mes_report_reverse_request q ON (q.id, q.tenant_id, q.factory_code)
									= (x.reverse_request_id, x.tenant_id, x.factory_code)
								WHERE (x.tenant_id, x.factory_code, x.report_id, x.child_reverse_request_id, x.del_flag)
									= (r.tenant_id, r.factory_code, r.id, r.reverse_request_id, '0')
									AND NOT x.active AND (q.status, q.del_flag, q.approved) = ('APPROVED', '0', true)
									AND q.reviewer_id > 0 AND q.handled_time IS NOT NULL
							) THEN 0
					END AS quantity
				FROM keys k JOIN mom_mes.mes_task_report r
					ON (r.tenant_id, r.factory_code, r.task_code, r.produce_task_code)
						= (k.tenant_id, k.factory_code, k.task_code, k.code)
				WHERE r.del_flag IS DISTINCT FROM '1'
					AND NOT (r.execution_kind IS NOT DISTINCT FROM 'ROUTE_RETURN' AND r.route_return_id IS NOT NULL)
				UNION ALL
				SELECT r.task_code, r.produce_task_code, r.mat_code, r.report_unit, r.del_flag, 'NG',
					CASE
						WHEN r.source_version IS DISTINCT FROM 'MES_PRODUCTION_NG_SOURCE_V1'
							OR r.timing_accepted_at IS NULL THEN NULL
						WHEN r.unqualified_num = 1 AND EXISTS (
							SELECT 1 FROM mom_mes.mes_outsource_ng_reverse_527 x
							WHERE (x.tenant_id, x.factory_code, x.report_id, x.status)
								= (r.tenant_id, r.factory_code, r.id, 'POSTED')
						) THEN 0
						WHEN r.unqualified_num > 0 THEN r.unqualified_num
					END
				FROM keys k JOIN mom_mes.mes_task_report_unqualified r
					ON (r.tenant_id, r.factory_code, r.task_code, r.produce_task_code)
						= (k.tenant_id, k.factory_code, k.task_code, k.code)
				WHERE r.del_flag IS DISTINCT FROM '1'
			), measured AS (
				SELECT e.task_code, e.produce_task_code,
					CASE WHEN bool_and((e.mat_code IS NOT NULL AND e.del_flag = '0' AND e.quantity >= 0
						AND e.quantity &lt; 'Infinity'::numeric AND nullif(btrim(e.report_unit), '') IS NOT NULL
						AND e.report_unit = btrim(e.report_unit)) IS TRUE)
						AND min(e.mat_code) = max(e.mat_code) AND min(e.report_unit) = max(e.report_unit)
						THEN min(e.report_unit) END AS observed_unit,
					min(e.mat_code) AS material,
					coalesce(sum(e.quantity) FILTER (WHERE e.kind = 'GOOD'), 0) AS good,
					coalesce(sum(e.quantity) FILTER (WHERE e.kind = 'NG'), 0) AS ng
				FROM sources e
				GROUP BY e.task_code, e.produce_task_code
			)
			SELECT p.route_code, p.route_name, p.source_route_node_code, p.mat_code,
				p.complete_num,
				CASE WHEN u.produce_task_code IS NULL AND p.un_pass_num = 0 THEN 0
					WHEN u.observed_unit IS NOT NULL AND u.material = p.mat_code
						AND (p.un_pass_num = 0 OR p.un_pass_num = u.ng) THEN u.ng
				END AS un_pass_num,
				t.order_id, t.bundle, t.content_hash,
				CASE WHEN u.observed_unit IS NOT NULL AND u.material = p.mat_code AND u.good = p.complete_num
					THEN u.observed_unit END AS observed_unit,
				u.produce_task_code IS NOT NULL AS has_reports
			FROM operations p
			LEFT JOIN measured u ON (u.task_code, u.produce_task_code) = (p.task_code, p.code)
			LEFT JOIN LATERAL (
				SELECT min(o.id) AS order_id, min(o.engineering_bundle_snapshot) AS bundle,
					min(o.engineering_content_hash) AS content_hash
				FROM mom_mes.mes_task o
				WHERE (o.tenant_id, o.factory_code, o.code) = (p.tenant_id, p.factory_code, p.task_code)
				HAVING count(*) = 1 AND bool_and((
					o.del_flag = '0' AND o.mat_code = p.mat_code AND o.process_route_id = p.process_route_id
					AND o.process_route_code = p.process_route_code AND o.engineering_release_id > 0
					AND o.resource_type IS DISTINCT FROM 'REWORK' AND nullif(btrim(o.rework_request_id), '') IS NULL
					AND o.rework_material_plan_id IS NULL
				) IS TRUE) AND NOT EXISTS (
					SELECT 1 FROM mom_mes.mes_produce_task other
					WHERE (other.tenant_id, other.factory_code, other.task_code) = (p.tenant_id, p.factory_code, p.task_code)
						AND other.id &lt;&gt; p.id
						AND (other.code = p.code OR other.source_route_node_code = p.source_route_node_code)
				)
			) t ON true
			</script>
			""")
	List<DefectBasis> selectDefectBasis(@Param("tenantId") Long tenantId, @Param("factoryCode") String factoryCode,
			@Param("from") LocalDateTime from, @Param("to") LocalDateTime to, @Param("endExclusive") boolean endExclusive);

	/**
	 * @param routeCode 工序编码
	 * @param routeName 工序名称
	 * @param sourceRouteNodeCode 下达时冻结的工艺节点编码
	 * @param matCode 工序实际产出物料
	 * @param completeNum 该工序当前累计合格报工量
	 * @param unPassNum 该工序原不良报工扣除正式冲销后的净量，累计量矛盾时为空
	 * @param orderId 同组织的唯一原工单主键，缺少可靠归属时为空
	 * @param bundle 原工单发布时保存的工程包正文
	 * @param contentHash 原工程包指纹
	 * @param observedUnit 原报工材料、净量和原单位可核时的原单位
	 * @param hasReports 是否存在本工序原报工记录
	 */
	record DefectBasis(String routeCode, String routeName, String sourceRouteNodeCode, String matCode,
			BigDecimal completeNum, BigDecimal unPassNum, Long orderId, String bundle, String contentHash,
			String observedUnit, boolean hasReports) {
	}
}
