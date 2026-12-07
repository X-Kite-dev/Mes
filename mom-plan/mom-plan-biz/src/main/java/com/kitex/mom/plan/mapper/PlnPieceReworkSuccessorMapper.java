package com.kitex.mom.plan.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 核对 MES 再次完工原件上的冻结来源与实际 PLAN 正向回执。 */
@Mapper
public interface PlnPieceReworkSuccessorMapper {

    /**
     * @param outboxId MES 原件主键
     * @param completionVersion 本次完工世代
     * @param planRequestId 本次永久发送原号
     * @param callbackRequestId PLAN 侧单件正向入账原号
     * @param issueId 原一件冲减锁定的下达单
     * @param issueNo 本件原来源计划号
     * @param productCode 原来源工单产品
     */
    record Source(Long outboxId, Integer completionVersion, String planRequestId, String callbackRequestId,
                  Long issueId, String issueNo, String productCode) {
    }

    @Select("""
            SELECT to_regprocedure('mom_mes.piece_rework_successor_plan_source_461(bigint,text,bigint)') IS NOT NULL
            """)
    boolean installed();

    /** 只读取已提交的同组织正式发送证据。 */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("""
            SELECT outbox_id, completion_version, plan_request_id, callback_request_id, issue_id, issue_no, product_code
            FROM mom_mes.piece_rework_successor_plan_source_461(#{tenant}, #{factory}, #{outbox})
            """)
    Source source(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("outbox") Long outbox);

    /** 先锁原下达主键，排除同号改归属后认领本件。 */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("""
            SELECT i.id FROM mom_plan.pln_issue i
            WHERE (i.tenant_id,i.factory_code,i.id,i.issue_no,i.product_code)
                =(#{tenant},#{factory},#{source.issueId},#{source.issueNo},#{source.productCode})
              AND i.del_flag='0'
            FOR UPDATE OF i
            """)
    Long lockIssue(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("source") Source source);

    /** 即使下达单后来归档，原号重试也能读到永久的一件正向回执。 */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("""
            SELECT mom_plan.piece_rework_successor_receipt_461(#{tenant}, #{factory},
                #{source.callbackRequestId}, #{source.issueId}, #{source.issueNo}, #{source.productCode})::text
            """)
    String receiptId(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("source") Source source);
}
