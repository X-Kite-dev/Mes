package com.kitex.mom.mes.service;

import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.enums.MesSourceQuantityKind;

import java.math.BigDecimal;

/**
 * 将MES执行偏差按APS执行批次来源账精确归集并幂等回写PLAN。
 */
public interface MesApsSourceQuantityService {
    /** 在当前 MES 事务登记质量判退或返工完工及待投递的逐来源 PLAN 原件。 */
    void recordDeferred(
            MesTaskEntity sourceTask,
            String requestId,
            MesSourceQuantityKind kind,
            BigDecimal quantityDelta,
            String sourceReference,
            String content);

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
