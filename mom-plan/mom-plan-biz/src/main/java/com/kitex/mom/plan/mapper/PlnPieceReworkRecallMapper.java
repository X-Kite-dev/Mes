package com.kitex.mom.plan.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.mom.plan.dto.PlanPieceReworkRecallDTO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 通过 PLAN 受控函数永久记账并返回同一原号的冲减凭证。
 */
@Mapper
public interface PlnPieceReworkRecallMapper {

    @Select("""
            SELECT to_regprocedure(
                'mom_plan.post_piece_rework_withdrawal_460(bigint,text,bigint,text,text,text,bigint,bigint,text,bigint)'
            ) IS NOT NULL
            """)
    boolean installed();

    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select(value = """
            SELECT mom_plan.post_piece_rework_withdrawal_460(
                #{tenant}, #{command.factoryCode}, #{command.reportId}, #{command.withdrawalRequestId},
                #{command.issueNo}, #{command.originalPlanRequestId}, #{command.originalPlanReceiptId},
                #{command.approvalId}, #{command.approvalFingerprint}, #{actor}
            )::text
            """, affectData = true)
    String compensate(@Param("tenant") Long tenant, @Param("actor") Long actor,
                      @Param("command") PlanPieceReworkRecallDTO.Command command);

    /** 新入口获授执行权限后才分流，升级期间首轮仍可使用原合同。 */
    @Select("""
            SELECT coalesce(has_function_privilege(to_regprocedure(
                'mom_plan.post_piece_rework_withdrawal_468(bigint,text,bigint,text,text,text,bigint,bigint,text,bigint)'
            ), 'EXECUTE'), false)
            """)
    boolean roundAwareInstalled();

    /** 按实际当轮正向入账和质检作废办理，并沿原撤回号回读。 */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select(value = """
            SELECT mom_plan.post_piece_rework_withdrawal_468(
                #{tenant}, #{command.factoryCode}, #{command.reportId}, #{command.withdrawalRequestId},
                #{command.issueNo}, #{command.originalPlanRequestId}, #{command.originalPlanReceiptId},
                #{command.approvalId}, #{command.approvalFingerprint}, #{actor}
            )::text
            """, affectData = true)
    String compensateRound(@Param("tenant") Long tenant, @Param("actor") Long actor,
            @Param("command") PlanPieceReworkRecallDTO.Command command);
}
