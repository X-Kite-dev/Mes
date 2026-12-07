package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.Date;
import java.util.List;

/** 逐件返工再次完工的 PLAN 发送原件及投递进度。 */
@Mapper
public interface MesPieceReworkSuccessorPlanMapper {

    /** @param id 待发原件主键
     * @param tenantId 原件租户
     * @param factoryCode 原件工厂 */
    record Candidate(Long id, Long tenantId, String factoryCode) {
    }

    /**
     * @param id 待发原件主键
     * @param completionVersion 本次实际完工世代
     * @param planRequestId 本次发送永久编号
     * @param callbackRequestId 本次 PLAN 单件正向入账号
     * @param issueNo 本件原来源计划号
     * @param status 首次待发、延迟重试或已收
     * @param attemptCount 提交过的投递次数
     * @param nextAttemptAt 尚未收妥时的下次投递时间
     */
    record Delivery(Long id, Integer completionVersion, String planRequestId, String callbackRequestId,
                    String issueNo, String status, Long attemptCount, Date nextAttemptAt) {
    }

    @Select("""
            SELECT to_regprocedure(
                'mom_mes.enqueue_piece_rework_successor_plan_461(bigint,text,bigint,integer,bigint,bigint)'
            ) IS NOT NULL
            """)
    boolean installed();

    /** 由本次实际完工事务同时登记精确来源一件和其发送原件。 */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select(value = """
            SELECT mom_mes.enqueue_piece_rework_successor_plan_461(
                #{tenant},#{factory},#{task},#{version},#{event},#{outbox})
            """, affectData = true)
    Long enqueue(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("task") Long task,
                 @Param("version") int version, @Param("event") long event, @Param("outbox") long outbox);

    /** 独立任务扫描有限条实际到期原件，发给 PLAN 前须恢复这一行的真实组织。 */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("""
            SELECT id, tenant_id, factory_code FROM mom_mes.mes_piece_rework_successor_plan_outbox
            WHERE status IN ('PENDING','RETRY_WAIT') AND next_attempt_at<=#{now}
            ORDER BY next_attempt_at,id LIMIT 50
            """)
    List<Candidate> due(@Param("now") Date now);

    /** 同一原件在单次投递期间持有本地行锁，正式 PLAN 回执允许原号重取。 */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("""
            SELECT id, completion_version, plan_request_id, callback_request_id, issue_no, status,
                attempt_count, next_attempt_at
            FROM mom_mes.mes_piece_rework_successor_plan_outbox
            WHERE (tenant_id,factory_code,id)=(#{tenant},#{factory},#{id})
            FOR UPDATE
            """)
    Delivery lock(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("id") Long id);

    /** 保存同次投递进度。传入回执时，数据库会核对对应原账。 */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Update("""
            UPDATE mom_mes.mes_piece_rework_successor_plan_outbox
            SET status=#{status}, attempt_count=attempt_count+1, next_attempt_at=#{next},
                received_at=#{received}, last_error=#{error}, positive_receipt_id=#{receipt}
            WHERE (tenant_id,factory_code,id,attempt_count)=(#{tenant},#{factory},#{id},#{previous})
              AND status IN ('PENDING','RETRY_WAIT')
            """)
    int progress(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("id") Long id,
                 @Param("previous") long previous, @Param("status") String status, @Param("next") Date next,
                 @Param("received") Date received, @Param("error") String error, @Param("receipt") Long receipt);
}
