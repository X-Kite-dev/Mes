package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.IdUtil;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.mapper.MesPieceReworkSuccessorPlanMapper;
import com.kitex.mom.plan.dto.PlanPieceReworkSuccessorDTO;
import com.kitex.mom.plan.feign.RemotePlnPieceReworkSuccessorService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Objects;

/** 逐件返工再次完工的本地计划分录与独立发送。 */
@Service
@RequiredArgsConstructor
public class MesPieceReworkSuccessorPlan {

    private final MesPieceReworkSuccessorPlanMapper outboxes;
    private final RemotePlnPieceReworkSuccessorService plan;

    /**
     * 按本次正式返工报告冻结一件 PLAN 待发，与 QMS 待发同事务保存。
     *
     * @param task 当前已完工的实际逐件返工单
     * @param version 本次完工世代
     * @return 本次 PLAN 待发原件主键
     */
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public Long prepare(MesTaskEntity task, int version) {
        MesQualityGateSourceEvidence.scope();
        if (task == null || task.getId() == null || task.getId() <= 0 || version <= 0
                || !Objects.equals(task.getTenantId(), TenantContextHolder.getTenantId())
                || !Objects.equals(task.getFactoryCode(), FactoryContextHolder.getFactoryCode())
                || !outboxes.installed()) {
            throw new CheckedException("再次完工的计划原件缺少实际组织、返工单或升级目录");
        }
        Long result = outboxes.enqueue(task.getTenantId(), task.getFactoryCode(), task.getId(), version,
                IdUtil.getSnowflakeNextId(), IdUtil.getSnowflakeNextId());
        if (result == null || result <= 0) {
            throw new CheckedException("再次完工的计划待发原件未保存");
        }
        return result;
    }

    /** 升级前没有本类新原件，既有后台周期可继续正常执行。 */
    public List<MesPieceReworkSuccessorPlanMapper.Candidate> candidates() {
        MesSourceQuantityPlanOutbox.background();
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new CheckedException("再次完工计划待发须从独立后台扫描");
        }
        return outboxes.installed() ? outboxes.due(Date.from(Instant.now())) : List.of();
    }

    /** 只在后台的实际组织内发送同一原号，远端应答未知时有界退避。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public boolean deliver(Long id) {
        MesSourceQuantityPlanOutbox.background();
        MesQualityGateSourceEvidence.scope();
        Long tenant = TenantContextHolder.getTenantId();
        String factory = FactoryContextHolder.getFactoryCode();
        var delivery = outboxes.lock(tenant, factory, id);
        if (delivery == null || "RECEIVED".equals(delivery.status())) {
            return false;
        }
        if (delivery.nextAttemptAt().after(Date.from(Instant.now()))) {
            return false;
        }
        long previous = delivery.attemptCount();
        Long receiptId = null;
        String failure = null;
        try {
            var response = plan.receive(new PlanPieceReworkSuccessorDTO.Command(
                    factory, id, delivery.completionVersion(), delivery.planRequestId()));
            var receipt = response != null && response.isOk() ? response.getData() : null;
            if (receipt == null || !Objects.equals(receipt.outboxId(), id.toString())
                    || !Objects.equals(receipt.completionVersion(), delivery.completionVersion())
                    || !Objects.equals(receipt.planRequestId(), delivery.planRequestId())
                    || !Objects.equals(receipt.callbackRequestId(), delivery.callbackRequestId())
                    || !Objects.equals(receipt.issueNo(), delivery.issueNo())) {
                throw new CheckedException("PLAN 尚未确认本件再次完工原号");
            }
            receiptId = Long.valueOf(receipt.receiptId());
            if (receiptId <= 0) {
                receiptId = null;
                throw new CheckedException("PLAN 正向回执主键无效");
            }
        } catch (RuntimeException ex) {
            failure = "再次完工 PLAN 回执待确认：" + ex.getClass().getSimpleName();
        }

        Instant now = Instant.now();
        int affected;
        if (receiptId != null) {
            affected = outboxes.progress(tenant, factory, id, previous, "RECEIVED",
                    null, Date.from(now), null, receiptId);
        } else {
            long delay = Math.min(3600000L, 30000L * (1L << Math.min(7L, previous)));
            affected = outboxes.progress(tenant, factory, id, previous, "RETRY_WAIT",
                    Date.from(now.plusMillis(delay)), null, failure, null);
        }
        if (affected != 1) {
            throw new CheckedException("再次完工 PLAN 通知进度未保存，将沿原号重试");
        }
        return receiptId != null;
    }
}
