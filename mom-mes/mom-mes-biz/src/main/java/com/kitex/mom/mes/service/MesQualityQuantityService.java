package com.kitex.mom.mes.service;

import com.kitex.mom.mes.dto.MesQualityGateDecision;

import java.math.BigDecimal;

/**
 * 把QMS判定数量同步为MES报工和线边库存的可用/隔离数量。
 */
public interface MesQualityQuantityService {

    /** 按工序原报工同步质量结果，并返回可供人工复核的工序有效产出和质量汇总。 */
    MesQualityGateDecision reconcile(String produceTaskCode, MesQualityGateDecision decision);

    /** 报工、完工在原生产事务内同步待判产出，只消费执行判定；无需逐次读取全工序历史数量。 */
    MesQualityGateDecision reconcileForExecution(String produceTaskCode, MesQualityGateDecision decision);

	/** 组合报工的质量判退与同批产出同事务记账，PLAN 由现有后台通知。 */
	MesQualityGateDecision reconcileForCombinedReport(String produceTaskCode, MesQualityGateDecision decision);

    /** 按已登记的独立复检任务核累计处置量，业务回执只汇总该工序需复检的产出。 */
    MesQualityGateDecision reconcileRework(
            String produceTaskCode,
            Long qmsTaskId,
            BigDecimal usableNum,
            BigDecimal handledNum,
            boolean allQualified);

    /**
     * 在根业务锁内重新核候选冻结依据，供正式应用事务调用；不接受客户端判定对象。
     */
    MesQualityGateDecision reconcileEvent(
            String produceTaskCode, Long recordId, Long eventId, java.util.Date appliedAt);
}
