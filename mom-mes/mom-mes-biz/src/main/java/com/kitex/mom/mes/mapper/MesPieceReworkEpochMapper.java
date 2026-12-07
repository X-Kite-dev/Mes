package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.mom.mes.dto.MesPieceReworkEpochResultDTO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 重报完工待发与原件撤回占用，查询和写入均按实际组织及完成版本定位。 */
@Mapper
public interface MesPieceReworkEpochMapper {

    @Select("SELECT to_regprocedure('mom_mes.read_piece_rework_epoch_461(bigint,text,bigint,integer)') IS NOT NULL")
    boolean installed();

    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("SELECT mom_mes.read_piece_rework_epoch_461(#{tenant}, #{factory}, #{task}, #{version})::text")
    String read(@Param("tenant") Long tenant, @Param("factory") String factory,
            @Param("task") Long task, @Param("version") int version);

    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select(value = """
            SELECT mom_mes.capture_piece_rework_epoch_461(#{tenant}, #{factory}, #{task}, #{version}, #{outbox}, #{plan})
            """, affectData = true)
    Integer capture(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("task") Long task,
            @Param("version") int version, @Param("outbox") Long outbox, @Param("plan") Long plan);

    @Select("SELECT to_regclass('mom_mes.mes_piece_rework_recall_intent') IS NOT NULL")
    boolean recallInstalled();

    /** 已冻结的对应轮次在三域撤回完成前暂停原完工回传与复检写入。 */
    default boolean recallInProgress(Long tenant, String factory, Long task, int version) {
        return recallExists(tenant, factory, task, version, version > 0 && installed());
    }

    /** 按轮读取真实完工原件。分段升级时 SQL 只引用已经部署的完工表。 */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("""
            <script>
            SELECT EXISTS (
                SELECT 1 FROM mom_mes.mes_piece_rework_recall_intent i
                <choose>
                  <when test="epoch">
                    JOIN mom_mes.mes_piece_rework_epoch_outbox a
                      ON (a.tenant_id,a.factory_code,a.rework_report_id) = (i.tenant_id,i.factory_code,i.report_id)
                  </when>
                  <otherwise>
                    JOIN mom_mes.mes_rework_completion_attempt a
                      ON (a.tenant_id,a.factory_code,a.rework_report_id) = (i.tenant_id,i.factory_code,i.report_id)
                  </otherwise>
                </choose>
                JOIN mom_mes.mes_report_reverse_request r
                  ON (r.tenant_id,r.factory_code,r.id,r.report_id) = (i.tenant_id,i.factory_code,i.approval_id,i.report_id)
                WHERE (i.tenant_id,i.factory_code,a.rework_task_id,a.completion_version)
                    = (#{tenant}, #{factory}, #{task}, #{version})
                  AND r.del_flag='0' AND r.status='SUBMITTED'
            )
            </script>
            """)
    boolean recallExists(@Param("tenant") Long tenant, @Param("factory") String factory,
            @Param("task") Long task, @Param("version") int version, @Param("epoch") boolean epoch);

    /** 验证本轮 QMS 原件及事件顺序，按需保存本次已实际应用的本地回执。 */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select(value = """
            SELECT mom_mes.synchronize_piece_rework_epoch_result_461(
                #{tenant}, #{factory}, #{task}, #{result.caseRequestId}, #{result.completionRequestId},
                #{result.completionVersion}, CAST(#{result.reportId} AS bigint),
                CAST(#{result.completionReceiptId} AS bigint), CAST(#{result.inspectionId} AS bigint),
                CAST(#{result.resultEventId} AS bigint), #{result.sequence}, #{result.resultFingerprint},
                #{result.conclusion}, #{result.total}, #{result.usable}, #{result.handled}, #{recorded})
            """, affectData = true)
    Integer synchronizeResult(@Param("tenant") Long tenant, @Param("factory") String factory,
            @Param("task") Long task, @Param("result") MesPieceReworkEpochResultDTO result,
            @Param("recorded") boolean recorded);
}
