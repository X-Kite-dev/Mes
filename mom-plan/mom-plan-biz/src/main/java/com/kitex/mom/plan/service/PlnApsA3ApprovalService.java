package com.kitex.mom.plan.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.kitex.mom.plan.dto.PlnApsCaseDTO;
import com.kitex.mom.plan.dto.PlnApsDecisionDTO;
import com.kitex.mom.plan.entity.PlnApsA3ApprovalEntity;

/**
 * PLAN 自有的 APS A3 送审、异岗审核和发布凭证服务。
 */
public interface PlnApsA3ApprovalService extends IService<PlnApsA3ApprovalEntity> {

    /**
     * 查询当前案件最近一条审批记录；案件访问范围由服务端校验。
     */
    PlnApsDecisionDTO.Approval current(Long caseId);

    /**
     * 计划员冻结 A2 候选及证据并送审。
     */
    PlnApsDecisionDTO.Approval submit(Long caseId, PlnApsDecisionDTO.ApprovalSubmitCommand command);

    /**
     * 与申请人和 A2 选案人不同的实名账号审批或驳回。
     */
    PlnApsDecisionDTO.Approval decide(Long caseId, PlnApsDecisionDTO.ApprovalDecisionCommand command);

    /**
     * 发布事务内取得案件锁，按原请求号核验当前组织、审批人和冻结证据。
     * 已消费的审批仅可用于回读原单，首次发布还须核对最新选案事实。
     *
     * @param caseId 当前工厂案件主键
     * @param command 原审批对应的发布请求
     * @return 取得锁后读取的案件及其批准或已消费的审批
     */
    Publication authorizePublication(Long caseId, PlnApsDecisionDTO.PublishCommand command);

    /**
     * 同一发布事务内经核验的原件。
     *
     * @param apsCase 锁内读取的案件及其当前执行状态
     * @param approval 与请求、操作人及冻结指纹匹配的审批
     */
    record Publication(PlnApsCaseDTO apsCase, PlnApsA3ApprovalEntity approval) {
    }

    /**
     * 正式发布成功后，在同一事务内将审批标记为已消费。
     */
    void consume(PlnApsA3ApprovalEntity approval);
}
