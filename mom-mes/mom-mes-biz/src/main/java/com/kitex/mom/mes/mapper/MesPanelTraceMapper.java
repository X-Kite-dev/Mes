package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.mom.mes.dto.MesPanelTraceDTO.Candidate;
import com.kitex.mom.mes.dto.MesPanelTraceDTO.ChildPass;
import com.kitex.mom.mes.dto.MesPanelTraceDTO.QualityRelease;
import com.kitex.mom.mes.dto.MesPanelTraceDTO.Source;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 从原母板和产出永久账读取谱系。全部关联显式限定实际租户与工厂。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface MesPanelTraceMapper {
	/**
	 * 联产拆板沿第 489 节的永久母件身份读取跨确认结果。同码的另一原报工仍是独立母件。
	 * 旧同质拆板允许多来源，以完整原报工集合关联各次确认。未确认采集仅显示自身现场观察。
	 */
	String PANEL_SCOPE = """
			WITH anchor AS (
			    SELECT s.id, s.tenant_id, s.factory_code, s.canonical_identifier, s.survey_version, s.status,
			        ARRAY(SELECT DISTINCT p.source_report_id FROM mom_mes.mes_physical_position_source p
			            WHERE (p.survey_id, p.tenant_id, p.factory_code) = (s.id, s.tenant_id, s.factory_code)
			              AND p.del_flag = '0' ORDER BY p.source_report_id) AS report_ids
			    FROM mom_mes.mes_physical_position_survey s
			    WHERE (s.id, s.tenant_id, s.factory_code) = (#{survey}, #{tenant}, #{factory}) AND s.del_flag = '0'
			), panel_surveys AS (
			    SELECT a.id FROM anchor a
			    UNION
			    SELECT s.id FROM anchor a
			    JOIN mom_mes.mes_physical_position_source linked ON (linked.tenant_id, linked.factory_code) = (a.tenant_id, a.factory_code)
			        AND linked.source_report_id = ANY(a.report_ids) AND linked.del_flag = '0'
			    JOIN mom_mes.mes_physical_position_survey s ON (s.id, s.tenant_id, s.factory_code, s.canonical_identifier)
			        = (linked.survey_id, linked.tenant_id, linked.factory_code, a.canonical_identifier) AND s.del_flag = '0'
			    WHERE a.status = 'CONFIRMED' AND s.status = 'CONFIRMED'
			      AND ('MES_PHYSICAL_POSITION_SURVEY_V2' IN (a.survey_version, s.survey_version)
			        OR a.report_ids = ARRAY(SELECT DISTINCT p.source_report_id FROM mom_mes.mes_physical_position_source p
			            WHERE (p.survey_id, p.tenant_id, p.factory_code) = (s.id, s.tenant_id, s.factory_code)
			              AND p.del_flag = '0' ORDER BY p.source_report_id))
			)
			""";

	/** 普通库存查询在未部署拆板前仍可使用；拼板查询单独要求永久账目录完整。 */
	@Select("""
			SELECT to_regclass('mom_mes.mes_physical_position_survey') IS NOT NULL
			    AND to_regclass('mom_mes.mes_physical_position_source') IS NOT NULL
			    AND to_regclass('mom_mes.mes_physical_position_slot') IS NOT NULL
			    AND to_regclass('mom_mes.mes_physical_position_consumption') IS NOT NULL
			    AND to_regclass('mom_mes.mes_physical_transform_execution') IS NOT NULL
			    AND to_regclass('mom_mes.mes_physical_transform_output') IS NOT NULL
			    AND to_regclass('mom_mes.mes_physical_transform_command') IS NOT NULL
			""")
	boolean available();

	/**
	 * 精确匹配母板规范码、该板原报工提交的完整码或已实际拆出的子板码。
	 * 旧外码复用时返回实际关联的各次采集，不按当前映射结果或最近一条替代。
	 */
	@Select("""
			WITH matched AS (
			    SELECT s.id AS survey_id, NULL::bigint AS output_id, NULL::varchar AS position_code
			    FROM mom_mes.mes_physical_position_survey s
			    WHERE (s.tenant_id, s.factory_code, s.canonical_identifier) = (#{tenant}, #{factory}, #{code})
			      AND s.del_flag = '0'
			    UNION
			    SELECT p.survey_id, NULL::bigint, NULL::varchar
			    FROM mom_mes.mes_task_report r
			    JOIN mom_mes.mes_physical_position_source p ON (p.tenant_id, p.factory_code, p.source_report_id)
			        = (r.tenant_id, r.factory_code, r.id) AND p.del_flag = '0'
			    WHERE (r.tenant_id, r.factory_code, r.submitted_identifier) = (#{tenant}, #{factory}, #{code})
			    UNION
			    SELECT p.survey_id, o.id, p.position_code
			    FROM mom_mes.mes_physical_transform_output o
			    JOIN mom_mes.mes_physical_position_consumption p ON (p.tenant_id, p.factory_code, p.execution_id,
			        p.output_id, p.position_code, p.output_identifier) = (o.tenant_id, o.factory_code, o.execution_id,
			        o.id, o.position_code, o.identifier) AND p.del_flag = '0'
			    WHERE (o.tenant_id, o.factory_code, o.identifier) = (#{tenant}, #{factory}, #{code})
			      AND o.del_flag = '0' AND o.object_type = 'SN' AND o.position_code IS NOT NULL
			)
			SELECT s.id::text AS survey_id, m.output_id::text AS output_id, m.position_code,
			    s.canonical_identifier AS panel_code, s.material_code, s.layout_code, s.status AS survey_status,
			    s.observed_time::text AS observed_at
			FROM matched m JOIN mom_mes.mes_physical_position_survey s
			    ON (s.id, s.tenant_id, s.factory_code) = (m.survey_id, #{tenant}, #{factory}) AND s.del_flag = '0'
			ORDER BY s.observed_time DESC, s.id DESC, m.output_id NULLS FIRST
			LIMIT #{limit} OFFSET #{offset}
			""")
	List<Candidate> candidates(@Param("tenant") long tenant, @Param("factory") String factory, @Param("code") String code,
			@Param("offset") long offset, @Param("limit") int limit);

	/** 原生产来源以库存及原报工 ID 回读，包括已结清或已冲销的历史。 */
	@Select("""
			SELECT p.stock_id::text AS stock_id, r.id::text AS source_report_id, r.task_code,
			    r.produce_task_code AS operation_code, r.arrange_code,
			    coalesce(r.submitted_identifier, r.transfer_code) AS original_scan_code,
			    trim_scale(p.native_quantity)::text AS quantity, p.native_unit AS unit, r.report_time::text AS report_at
			FROM mom_mes.mes_physical_position_source p
			LEFT JOIN mom_mes.mes_task_report r ON (r.tenant_id, r.factory_code, r.id) = (p.tenant_id, p.factory_code, p.source_report_id)
			WHERE (p.tenant_id, p.factory_code, p.survey_id) = (#{tenant}, #{factory}, #{survey}) AND p.del_flag = '0'
			ORDER BY p.stock_id
			""")
	List<Source> sources(@Param("tenant") long tenant, @Param("factory") String factory, @Param("survey") long survey);

	/**
	 * 每个已消费位都须核到一次正式执行、原命令及该位输出。保留缺链时的消费 ID，由服务显式拒绝。
	 * 出生流水按输出和实际库存 ID 双重关联，避免取当前同码库存代替原产出。
	 */
	@Select(PANEL_SCOPE + """
			SELECT u.id::text AS consumption_id, u.position_code, e.id::text AS execution_id, c.request_id,
			    s.request_id AS execution_survey_request_id, l.presence AS execution_presence,
			    e.applied_time::text AS applied_at, o.id::text AS output_id, o.identifier AS child_code, o.disposition,
			    coalesce(to_jsonb(o)->>'material_code', e.material_code) AS material_code,
			    coalesce(to_jsonb(o)->>'unit', e.output_unit) AS unit,
			    trim_scale(o.quantity)::text AS quantity, o.result_stock_id::text AS stock_id, f.id::text AS birth_flow_id
			FROM mom_mes.mes_physical_position_consumption u
			JOIN panel_surveys matches ON matches.id = u.survey_id
			JOIN mom_mes.mes_physical_position_survey s
			    ON (s.id, s.tenant_id, s.factory_code) = (u.survey_id, u.tenant_id, u.factory_code)
			LEFT JOIN mom_mes.mes_physical_position_slot l ON (l.tenant_id, l.factory_code, l.survey_id, l.position_code)
			    = (u.tenant_id, u.factory_code, u.survey_id, u.position_code) AND l.del_flag = '0'
			LEFT JOIN mom_mes.mes_physical_transform_execution e ON (e.id, e.tenant_id, e.factory_code, e.position_survey_id,
			    e.position_survey_fingerprint) = (u.execution_id, u.tenant_id, u.factory_code, u.survey_id, s.survey_fingerprint)
			    AND e.operation_type = 'DEPANEL' AND e.status = 'APPLIED' AND e.del_flag = '0'
			LEFT JOIN mom_mes.mes_physical_transform_command c ON (c.id, c.tenant_id, c.factory_code, c.execution_id,
			    c.request_fingerprint) = (e.command_id, e.tenant_id, e.factory_code, e.id, e.command_fingerprint)
			    AND c.status = 'APPLIED' AND c.del_flag = '0'
			LEFT JOIN mom_mes.mes_physical_transform_output o ON (o.id, o.tenant_id, o.factory_code, o.execution_id,
			    o.position_code, o.disposition) = (u.output_id, u.tenant_id, u.factory_code, e.id, u.position_code, u.disposition)
			    AND o.identifier IS NOT DISTINCT FROM u.output_identifier AND o.object_type = 'SN' AND o.del_flag = '0'
			LEFT JOIN mom_mes.mes_warehouse_inout f ON (f.id, f.tenant_id, f.factory_code, f.physical_transform_execution_id,
			    f.physical_transform_output_id, f.source_stock_id) = (o.in_flow_id, o.tenant_id, o.factory_code, e.id, o.id, o.result_stock_id)
			    AND f.operate_type = 'IN' AND f.del_flag = '0' AND f.operate_num = o.quantity
			    AND f.stock_before_num = 0 AND f.stock_after_num = o.quantity
			    AND (to_jsonb(o)->>'output_spec_key' IS NULL
			        OR (f.mat_code, f.mat_unit) = (to_jsonb(o)->>'material_code', to_jsonb(o)->>'unit'))
			    AND ((o.disposition = 'GOOD' AND f.biz_type = 'physical_transform_in' AND f.inspection_status = 'RELEASED')
			        OR (o.disposition = 'NG' AND f.biz_type = 'transform_ng_quarantine' AND f.inspection_status = 'PENDING'))
			WHERE (u.tenant_id, u.factory_code) = (#{tenant}, #{factory}) AND u.del_flag = '0'
			ORDER BY u.position_code
			""")
	List<ConsumedPosition> consumed(@Param("tenant") long tenant, @Param("factory") String factory, @Param("survey") long survey);

	/**
	 * 原轮次确实使用了本母板原采集的库存。取一个已证明的关联键交给既有整轮追溯，后者核全部投入及流水。
	 */
	@Select(PANEL_SCOPE + """
			SELECT min(i.stock_id)::text
			FROM mom_mes.mes_physical_transform_execution e
			JOIN panel_surveys matches ON matches.id = e.position_survey_id
			JOIN mom_mes.mes_physical_position_survey s ON (s.id, s.tenant_id, s.factory_code, s.survey_fingerprint)
			    = (e.position_survey_id, e.tenant_id, e.factory_code, e.position_survey_fingerprint) AND s.del_flag = '0'
			JOIN mom_mes.mes_physical_transform_input i ON (i.tenant_id, i.factory_code, i.execution_id) = (e.tenant_id, e.factory_code, e.id)
			    AND i.del_flag = '0'
			JOIN mom_mes.mes_physical_position_source p ON (p.tenant_id, p.factory_code, p.survey_id, p.stock_id, p.source_report_id)
			    = (s.tenant_id, s.factory_code, s.id, i.stock_id, i.source_report_id) AND p.del_flag = '0'
			WHERE (e.tenant_id, e.factory_code, e.id) = (#{tenant}, #{factory}, #{execution})
			  AND e.operation_type = 'DEPANEL' AND e.status = 'APPLIED' AND e.del_flag = '0'
			""")
	String provenRoundStock(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("survey") long survey, @Param("execution") long execution);

	/** 原追溯可在新版续站账尚未部署时继续使用。 */
	@Select("SELECT to_regclass('mom_mes.mes_panel_child_pass_509') IS NOT NULL")
	boolean continuationAvailable();

	/** 质量放行读回只在实际受控出生证明部署后启用。 */
	@Select("SELECT to_regprocedure('mom_mes.panel_child_verified_release_510(bigint,text,bigint)') IS NOT NULL")
	boolean releaseAvailable();

	/** 从正式异岗放行验证读取现有或已耗完的原子板放行凭证。 */
	@Select("""
			WITH actual AS MATERIALIZED (
			    SELECT mom_mes.panel_child_verified_release_510(#{tenant}, CAST(#{factory} AS text), #{output}) AS proof
			)
			SELECT proof->>'qualityCaseId' AS quality_case_id, r.id::text AS receipt_id, r.request_id,
			    proof->>'stockId' AS stock_id, proof->>'birthFlowId' AS birth_flow_id
			FROM actual
			JOIN mom_mes.mes_case_disposition_receipt r ON (r.id,r.tenant_id,r.factory_code)
			    = ((proof->>'qualityReleaseReceiptId')::bigint,#{tenant},#{factory})
			""")
	QualityRelease childRelease(@Param("tenant") long tenant, @Param("factory") String factory, @Param("output") long output);

	/** 查询实际扣减和已批准归还。原库存已归档或该报工已冲销时仍保留实际流水。 */
	@Select("""
			SELECT p.report_id::text AS report_id, r.request_id, r.arrange_code, r.report_time::text AS report_at,
			    p.stock_id::text AS stock_id, f.id::text AS out_flow_id,
			    p.restore_flow_id::text AS restore_flow_id, a.request_no AS reverse_request_no, r.task_code,
			    to_jsonb(p)#>>'{receiving_basis,source,sourceTaskCode}' AS source_task_code,
			    to_jsonb(p)#>>'{receiving_basis,source,outputSpecKey}' AS output_spec_key,
			    to_jsonb(p)#>>'{receiving_basis,source,equivalentQuantity}' AS equivalent_quantity,
			    to_jsonb(p)#>>'{receiving_basis,source,equivalentUnit}' AS equivalent_unit
			FROM mom_mes.mes_panel_child_pass_509 p
			JOIN mom_mes.mes_task_report r ON (r.id,r.tenant_id,r.factory_code)=(p.report_id,p.tenant_id,p.factory_code)
			LEFT JOIN mom_mes.mes_warehouse_inout f ON (f.id,f.tenant_id,f.factory_code,f.bill_id,f.source_stock_id,f.biz_type)
			    = (p.out_flow_id,p.tenant_id,p.factory_code,p.report_id,p.stock_id,'depanel_successor_out')
			    AND (f.operate_type,f.operate_num,f.stock_before_num,f.stock_after_num,f.stock_proof_version,f.del_flag)
			        = ('out',1,1,0,'STOCK_LINE_V1','0')
			LEFT JOIN mom_mes.mes_warehouse_inout back ON (back.id,back.tenant_id,back.factory_code,back.bill_id,
			    back.source_stock_id,back.biz_type)
			    = (p.restore_flow_id,p.tenant_id,p.factory_code,p.report_id,p.stock_id,'depanel_successor_restore')
			    AND (back.operate_type,back.operate_num,back.stock_before_num,back.stock_after_num,back.stock_proof_version,back.del_flag)
			        = ('in',1,0,1,'STOCK_LINE_V1','0')
			LEFT JOIN mom_mes.mes_report_reverse_request a ON (a.id,a.tenant_id,a.factory_code)
			    = (p.reverse_request_id,p.tenant_id,p.factory_code) AND a.status='APPROVED' AND back.id IS NOT NULL
			WHERE (p.tenant_id,p.factory_code,p.output_id)=(#{tenant},#{factory},#{output})
			ORDER BY r.report_time DESC, p.report_id DESC
			LIMIT #{limit} OFFSET #{offset}
			""")
	List<ChildPass> childPasses(@Param("tenant") long tenant, @Param("factory") String factory, @Param("output") long output,
			@Param("offset") long offset, @Param("limit") int limit);

	/** 已登记板位消费及实际产出证明；联接损坏时字段保留为空。 */
	record ConsumedPosition(String consumptionId, String positionCode, String executionId, String requestId,
			String executionSurveyRequestId, String executionPresence, String appliedAt, String outputId,
			String childCode, String disposition, String materialCode, String unit,
			String quantity, String stockId, String birthFlowId) {
	}
}
