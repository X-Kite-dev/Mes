package com.kitex.mom.plan.service;

import com.kitex.mom.mes.dto.MesTaskReceiveDTO;
import com.kitex.mom.plan.dto.PlnSchedulingBatchConfigureDTO;
import com.kitex.mom.plan.dto.PlnSchedulingBatchLedgerDTO;
import com.kitex.mom.plan.entity.PlnIssueEntity;

import java.time.LocalDateTime;
import java.util.List;

/** 正式计划的批次数量账，包括来源调整、工厂物料核验与锁定。 */
public interface PlnSchedulingBatchService {
    void initializeSingleBatches(Long taskId, List<PlnIssueEntity> issues);

    boolean configure(PlnSchedulingBatchConfigureDTO configureDTO);

    PlnSchedulingBatchLedgerDTO ledger(Long taskId);

    /** 读取待调整批次及当前物料分摊方式，数量与来源主键以精确文本传给编辑端。 */
    PlnSchedulingBatchLedgerDTO editableLedger(Long taskId);

    /** 下达整组选中批次前检查尚未接单的来源行，已核准的原工单无需重读当前物料。 */
    void validatePendingBatchQuantities(List<MesTaskReceiveDTO> pending);

    void validateBeforeLock(Long taskId);

    void lockIssueBatches(Long taskId, Long issueId, LocalDateTime lockTime);
}
