package com.kitex.mom.qms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.mom.qms.dto.QmsQuantityUnitContext.Entry;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 真实工序检验首样冻结和原始首判。所有读写显式使用实际租户、工厂和任务。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface QmsQuantityFirstPassMapper {

    /** 兼容未安装第537节的现场；缺能力时原质检仍办理。 */
    @Select("""
            SELECT COALESCE(has_function_privilege(
                to_regprocedure('mom_qms.quantity_first_pass_ready_537()'), 'EXECUTE'), false)
            """)
    boolean installed();

    /** 验证正式写入函数、权限及原凭证结构就绪。 */
    @Select("SELECT mom_qms.quantity_first_pass_ready_537()")
    boolean ready();

    /**
     * 首次样本之前按完整任务累计原交接，只保留有唯一原报工归属的整批。
     * 有兄弟报工、阶段、单位或命令归属冲突时，保留两行让调用方拒绝认证。
     */
    @Select("""
            SELECT h.report_id AS "reportId", h.arrange_id AS "arrangeId", h.record_id AS "recordId",
                   h.source_request_id AS "sourceRequestId", h.stage, h.unit,
                   SUM(CASE WHEN h.original_version IS NULL THEN h.quantity ELSE -h.quantity END) AS quantity,
                   MAX(h.mes_fingerprint) FILTER (WHERE h.original_version IS NULL) AS "mesFingerprint",
                   MIN(h.mes_fingerprint) FILTER (WHERE h.original_version IS NULL) AS "minMesFingerprint",
                   h.qms_fingerprint AS "sourceFingerprint"
            FROM mom_qms.qms_report_handover h
            WHERE h.tenant_id=#{tenant} AND h.factory_code=#{factory} AND h.task_id=#{task}
              AND NOT EXISTS (
                  SELECT 1 FROM mom_qms.qms_inspection_procedure_item_result_record r
                  WHERE CAST(r.task_id AS text)=CAST(#{task} AS text)
              )
            GROUP BY h.report_id,h.arrange_id,h.record_id,h.source_request_id,h.stage,h.unit,h.qms_fingerprint
            ORDER BY h.report_id,h.arrange_id,h.record_id,h.stage
            LIMIT 2
            """)
    List<Handover> firstHandover(
            @Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long task);

    /** 在父任务锁下申请首样冻结；数据库重新确认唯一原报工、有效数量和原交接状态。 */
    @Select("""
            SELECT mom_qms.quantity_first_pass_seal_537(
                #{tenant},#{factory},#{task},#{h.reportId},#{h.arrangeId},#{h.recordId},
                #{h.sourceRequestId},#{h.stage},#{node},#{h.unit},#{quantity},
                #{h.sourceFingerprint},#{basis},#{h.mesFingerprint},#{actor})
            """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    boolean seal(
            @Param("tenant") long tenant,
            @Param("factory") String factory,
            @Param("task") long task,
            @Param("h") Handover handover,
            @Param("node") String routeNode,
            @Param("quantity") int quantity,
            @Param("basis") String basisFingerprint,
            @Param("actor") long actor);

    /** 当前任务的首样冻结存在才进入首判收据验证。 */
    @Select("""
            SELECT EXISTS (SELECT 1 FROM mom_qms.qms_quantity_first_seal_537
                           WHERE tenant_id=#{tenant} AND factory_code=#{factory} AND task_id=#{task})
            """)
    boolean hasSeal(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long task);

    /** 原样本判定已在当前事务保存；只接受恰好一个正式RESULT事件。 */
    @Select("""
            SELECT id FROM mom_qms.qms_inspection_event
            WHERE tenant_id=#{tenant} AND factory_code=#{factory} AND task_id=#{task}
              AND inspection_type='PROCEDURE' AND event_type='RESULT'
            ORDER BY sequence_no LIMIT 2
            """)
    List<Long> resultEvents(
            @Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long task);

    /** 准备提交原首判收据；未变化的冻结范围及真实历史由数据库再次核验。 */
    @Select("""
            SELECT mom_qms.quantity_first_pass_finalize_537(
                #{tenant},#{factory},#{task},#{event},#{basis},#{eligible},
                #{passed,jdbcType=INTEGER},#{failed,jdbcType=INTEGER},CAST(#{evidence} AS jsonb))
            """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    boolean finalizeDecision(
            @Param("tenant") long tenant,
            @Param("factory") String factory,
            @Param("task") long task,
            @Param("event") long eventId,
            @Param("basis") String basisFingerprint,
            @Param("eligible") int eligible,
            @Param("passed") Integer passed,
            @Param("failed") Integer failed,
            @Param("evidence") String evidence);

    /** 识别已采用序号的任务，临时停用函数时仍能禁止回退到匿名采集。 */
    @Select("SELECT to_regclass('mom_qms.qms_quantity_unit_sample_538') IS NOT NULL")
    boolean ordinalInstalled();

    /** 可在未升级或角色尚未授权时安全探测批内序号入口。 */
    @Select("""
            SELECT COALESCE(has_function_privilege(
                to_regprocedure('mom_qms.quantity_unit_ready_538()'), 'EXECUTE'), false)
            """)
    boolean ordinalCallable();

    /** 验证实际样本、批内序号及原判定保护都已就绪。 */
    @Select("SELECT mom_qms.quantity_unit_ready_538()")
    boolean ordinalReady();

    /** 任何一个序号原件一经保存，任务即保持使用批内序号。 */
    @Select("""
            SELECT EXISTS (SELECT 1 FROM mom_qms.qms_quantity_unit_sample_538
                           WHERE tenant_id=#{tenant} AND factory_code=#{factory} AND task_id=#{task})
            """)
    boolean ordinalActive(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long task);

    /** 按原组织及原任务回读已占用序号；超过边界时由调用方拒绝截断。 */
    @Select("""
            SELECT detail_id::text AS "detailId", unit_ordinal AS "unitOrdinal"
            FROM mom_qms.qms_quantity_unit_sample_538
            WHERE tenant_id=#{tenant} AND factory_code=#{factory} AND task_id=#{task}
            ORDER BY detail_id,unit_ordinal LIMIT 5001
            """)
    List<Entry> ordinalEntries(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long task);

    /** 数量来自第537节的首样原件，按原送检单位计。 */
    @Select("""
            SELECT quantity FROM mom_qms.qms_quantity_first_seal_537
            WHERE tenant_id=#{tenant} AND factory_code=#{factory} AND task_id=#{task}
            """)
    Integer sealQuantity(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long task);

    /** 检查原报工和交接仍与所封首样范围相同；实际写入在数据库内再次加锁。 */
    @Select("SELECT mom_qms.quantity_first_pass_current_537(#{tenant},#{factory},#{task})")
    boolean sourceCurrent(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long task);

    /** 保存原生检项样本之后，以实际样本主键关联本批实物序号。 */
    @Select("""
            SELECT mom_qms.quantity_unit_mark_538(#{tenant},#{factory},#{task},#{detail},#{sample},#{ordinal},#{actor})
            """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    boolean markOrdinal(
            @Param("tenant") long tenant,
            @Param("factory") String factory,
            @Param("task") long task,
            @Param("detail") long detail,
            @Param("sample") long sample,
            @Param("ordinal") int ordinal,
            @Param("actor") long actor);

    /** 仅在所有原检项、全部实物序号与实际样本一致时返回确切首判。 */
    @Select("SELECT inspected,passed,failed FROM mom_qms.quantity_unit_counts_538(#{tenant},#{factory},#{task})")
    OrdinalCounts ordinalCounts(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long task);

    /** 同一原生正式判定事务中保存原首判及批内实物精确归属。 */
    @Select("""
            SELECT mom_qms.quantity_unit_finalize_538(
                #{tenant},#{factory},#{task},#{event},#{basis},#{eligible},
                #{passed},#{failed},CAST(#{evidence} AS jsonb))
            """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    boolean finalizeOrdinal(
            @Param("tenant") long tenant,
            @Param("factory") String factory,
            @Param("task") long task,
            @Param("event") long eventId,
            @Param("basis") String basisFingerprint,
            @Param("eligible") int eligible,
            @Param("passed") int passed,
            @Param("failed") int failed,
            @Param("evidence") String evidence);

    /**
     * @param inspected 所有原检项均填写的实物序号数，以原实送单位计
     * @param passed 所有原检项均合格的实物数，以原实送单位计
     * @param failed 至少一个原检项不合格的实物数，以原实送单位计
     */
    record OrdinalCounts(int inspected, int passed, int failed) {}

    /**
     * @param reportId 同一实际任务唯一交件的原报工主键
     * @param arrangeId 正向交接冻结的派工主键
     * @param recordId MES报检生成记录主键
     * @param sourceRequestId 该报检的原QMS创建请求号
     * @param stage 原检验阶段代码
     * @param unit 正向交接的原生产单位
     * @param quantity 正向交接减退回的整件净量，以冻结单位计
     * @param mesFingerprint 正向交接冻结MES质量证据指纹的最大值
     * @param minMesFingerprint 正向交接冻结MES质量证据指纹的最小值，需与最大值相同以判定证据一致
     * @param sourceFingerprint 正向交接冻结的QMS创建命令指纹
     */
    record Handover(long reportId, long arrangeId, long recordId, String sourceRequestId, String stage,
                    String unit, long quantity, String mesFingerprint, String minMesFingerprint,
                    String sourceFingerprint) {}
}
