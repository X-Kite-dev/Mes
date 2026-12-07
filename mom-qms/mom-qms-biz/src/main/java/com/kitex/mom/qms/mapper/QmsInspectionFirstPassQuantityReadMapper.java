package com.kitex.mom.qms.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 原数量报工全检的只读证据，按实际租户、工厂及所选检验任务查询。 */
@Mapper
public interface QmsInspectionFirstPassQuantityReadMapper {

    /** 原库尚未安装新增取证函数时保留原检验任务。 */
    @Select("SELECT to_regprocedure('mom_qms.quantity_first_pass_current_537(bigint,text,bigint)') IS NOT NULL "
            + "AND to_regclass('mom_qms.qms_quantity_first_decision_537') IS NOT NULL "
            + "AND to_regclass('mom_qms.qms_quantity_first_seal_537') IS NOT NULL")
    boolean installed();

    /** 只有精确报检创建号仍匹配才返回原冻结及原首次判定，同一快照核当前报工归属。 */
    @Select("""
            SELECT s.report_id::text AS "reportId", s.route_node_code AS "routeNodeCode",
                s.source_request_id AS "sourceRequestId", s.unit, s.quantity,
                d.passed_quantity AS "passedQuantity", d.failed_quantity AS "failedQuantity", d.reason,
                to_char(d.judged_at AT TIME ZONE 'UTC','YYYY-MM-DD"T"HH24:MI:SS.MS"Z"') AS "firstJudgedAt",
                mom_qms.quantity_first_pass_current_537(s.tenant_id,s.factory_code,s.task_id) AS current
            FROM mom_qms.qms_quantity_first_seal_537 s
            LEFT JOIN mom_qms.qms_quantity_first_decision_537 d
              ON (d.tenant_id,d.factory_code,d.task_id)=(s.tenant_id,s.factory_code,s.task_id)
            WHERE (s.tenant_id,s.factory_code,s.task_id,s.order_code,s.source_request_id)
                =(#{tenant},#{factory},#{task},#{order},#{request})
            """)
    Evidence read(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("task") Long task,
            @Param("order") String order, @Param("request") String request);

    /** 历史库可继续使用537原读取路径。 */
    @Select("SELECT to_regclass('mom_qms.qms_quantity_unit_decision_538') IS NOT NULL "
            + "AND to_regclass('mom_qms.qms_quantity_unit_sample_538') IS NOT NULL")
    boolean unitInstalled();

    /** 同一次正式RESULT的按件判定。源任务、事件或计量不一致时不采用。 */
    @Select("""
            SELECT v.inspected_quantity AS inspected, v.passed_quantity AS passed, v.failed_quantity AS failed,
                v.failed_ordinals[1] AS "firstFailedUnit"
            FROM mom_qms.qms_quantity_unit_decision_538 v
            JOIN mom_qms.qms_quantity_first_decision_537 d
              ON (d.tenant_id,d.factory_code,d.task_id,d.event_id)=(v.tenant_id,v.factory_code,v.task_id,v.event_id)
            WHERE (v.tenant_id,v.factory_code,v.task_id)=(#{tenant},#{factory},#{task})
            """)
    UnitDecision unitDecision(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("task") long task);

    /** 一件实物在实际初次全检中保存的全部原检项，不读取复检投影。 */
    @Select("""
            SELECT s.detail_id::text AS "detailId", r.detail_name AS "detailName", s.sample_id::text AS "sampleId",
                r.double_value::text AS "measuredValue", s.qualified
            FROM mom_qms.qms_quantity_unit_sample_538 s
            JOIN mom_qms.qms_inspection_procedure_item_result_record r ON r.id=s.sample_id
              AND r.task_id::text=s.task_id::text AND r.detail_id::text=s.detail_id::text AND r.qualified=s.qualified
            WHERE (s.tenant_id,s.factory_code,s.task_id,s.unit_ordinal)=(#{tenant},#{factory},#{task},#{ordinal})
            ORDER BY s.detail_id
            """)
    List<UnitCheck> unitChecks(@Param("tenant") Long tenant, @Param("factory") String factory,
            @Param("task") long task, @Param("ordinal") int ordinal);

    /** 旧部署缺少合批查询或当前运行角色未获授权时，继续使用已安装的单报工证据。 */
    @Select("""
            SELECT COALESCE(has_function_privilege(to_regprocedure(
                'mom_qms.merged_quantity_report_541(bigint,text,bigint)'), 'EXECUTE'), FALSE)
                AND COALESCE(has_function_privilege(to_regprocedure(
                'mom_qms.merged_quantity_unit_541(bigint,text,bigint,bigint,integer)'), 'EXECUTE'), FALSE)
            """)
    boolean mergedAvailable();

    /** 只读取所选检验任务中精确原报工的合批首判，不从其他原报工推算分配。 */
    @Select("""
            SELECT m.task_id::text AS "taskId", m.report_id::text AS "reportId", m.route_node_code AS "routeNodeCode",
                m.source_request_id AS "sourceRequestId", m.unit, m.quantity, m.passed, m.failed, m.current,
                to_char(m.first_judged_at AT TIME ZONE 'UTC','YYYY-MM-DD"T"HH24:MI:SS.MS"Z"') AS "firstJudgedAt",
                m.first_failed_unit AS "firstFailedUnit"
            FROM mom_qms.merged_quantity_report_541(#{tenant},#{factory},#{report}) m
            WHERE m.task_id=#{task} AND m.report_id=#{report}
            """)
    MergedEvidence mergedReport(@Param("tenant") Long tenant, @Param("factory") String factory,
            @Param("task") long task, @Param("report") long report);

    /** 原报工件序由数据库映射到合批样本；读取全量原检项及其实际样本。 */
    @Select("""
            SELECT m.detail_id AS "detailId", m.detail_name AS "detailName", m.sample_id AS "sampleId",
                m.measured_value AS "measuredValue", m.qualified
            FROM mom_qms.merged_quantity_unit_541(#{tenant},#{factory},#{task},#{report},#{ordinal}) m
            """)
    List<UnitCheck> mergedUnitChecks(@Param("tenant") Long tenant, @Param("factory") String factory,
            @Param("task") long task, @Param("report") long report, @Param("ordinal") int ordinal);

    /** 量按原实物单位计，只有已封定且可回读原件时才有已检量。 */
    record Evidence(String reportId, String routeNodeCode, String sourceRequestId, String unit, Integer quantity,
            Integer passedQuantity, Integer failedQuantity, String reason, String firstJudgedAt, boolean current) {
    }

    /**
     * @param taskId 共用的实际工序检验任务主键文本
     * @param reportId 合批中指定的原报工主键文本
     * @param routeNodeCode 原报工所属的冻结稳定路线节点
     * @param sourceRequestId 原检验任务创建时的实际报检号
     * @param unit 本原报工实物计量单位
     * @param quantity 本原报工被冻结的实送数量，不含其他原报工
     * @param passed 本原报工首轮合格量，未完成判定时为空
     * @param failed 本原报工首轮不合格量，未完成判定时为空
     * @param current 原报工和冻结份额当前是否仍可核实
     * @param firstJudgedAt 原生首判的 UTC 时点，未判时为空
     * @param firstFailedUnit 本原报工内第一件不合格的件序，无不良时为空
     */
    record MergedEvidence(String taskId, String reportId, String routeNodeCode, String sourceRequestId, String unit,
            Integer quantity, Integer passed, Integer failed, boolean current, String firstJudgedAt, Integer firstFailedUnit) {
    }

    /** 原实物已检、合格、不合格数量和首次不合格件的检索起点，以本次原全检单位计。 */
    record UnitDecision(int inspected, int passed, int failed, Integer firstFailedUnit) {
    }

    /** 原冻结检项ID及名称、成功采样记录主键、实测值原表示和首次判定。 */
    record UnitCheck(String detailId, String detailName, String sampleId, String measuredValue, boolean qualified) {
    }
}
