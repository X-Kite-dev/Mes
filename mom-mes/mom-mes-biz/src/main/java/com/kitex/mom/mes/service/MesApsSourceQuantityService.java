package com.kitex.mom.mes.service;

import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.entity.MesTaskReportUnqualifiedEntity;
import com.kitex.mom.mes.enums.MesSourceQuantityKind;

import java.math.BigDecimal;

/**
 * 将MES执行偏差按APS执行批次来源账精确归集并幂等回写PLAN。
 */
public interface MesApsSourceQuantityService {
    /**
     * 将已签发的一件判退量登记到原单件证明的计划，同时冻结待投递的 PLAN 通知。
     * @param task 已锁定的原生产工单
     * @param reportId 原报工主键
     * @param allocationId 原 APS 分配行，直接计划工单为空
     * @param issueNo 本件唯一归属的计划号
     */
    void rejectPiece(MesTaskEntity task, long reportId, Long allocationId, String issueNo);

    /**
     * 登记已建返工单的来源数量。逐件处置只记入该件的原计划，普通返工沿用批量分配。
     * @param source 原生产工单
     * @param rework 当前事务保存的返工单，携带原检验任务、处置明细和永久请求号
     */
    void recordReworkCreation(MesTaskEntity source, MesTaskEntity rework);

    /** 在当前 MES 事务登记质量判退、组合报工不良或返工完工及待投递的逐来源 PLAN 原件。 */
    void recordDeferred(
            MesTaskEntity sourceTask,
            String requestId,
            MesSourceQuantityKind kind,
            BigDecimal quantityDelta,
            String sourceReference,
            String content);

    /**
     * 在委外接续不良已批准撤回的事务内，逐来源冲减原不良分录并登记待发。
     * @param task 实际锁定的原工单，无 APS 或直接来源计划时不生成计划事件
     * @param report 已核准撤回的原不良记录，数量以产品基本单位计
     * @param applicationId 永久撤回申请主键，重放必须仍引用同一原报工
     */
    void reverseUnqualifiedExact(MesTaskEntity task, MesTaskReportUnqualifiedEntity report, long applicationId);

    /**
     * 按已锁定返工单的实际完工份额登记复检增量。放行与拒绝共同消耗本单完工余额。
     * @param source 原生产工单
     * @param rework 已登记实际复检任务的返工工单
     * @param kind 本次为复检放行或拒绝
     * @param delta 本次新增处置量，以产品基本单位计
     * @param cumulative 本结果类型的累计处置量，用于生成原协议的永久请求号
     */
    void recordReinspection(MesTaskEntity source, MesTaskEntity rework, MesSourceQuantityKind kind,
            BigDecimal delta, BigDecimal cumulative);

    /** 按原请求登记生产偏差或返工创建，并把各计划的增量回写 PLAN。 */
    void record(
            MesTaskEntity sourceTask,
            String requestId,
            MesSourceQuantityKind kind,
            BigDecimal quantityDelta,
            String sourceReference,
            String content);
}
