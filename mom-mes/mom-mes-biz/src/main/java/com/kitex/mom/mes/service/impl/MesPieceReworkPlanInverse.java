package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.StrUtil;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.mapper.MesApsSourceQuantityEventMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;

/** 使正式逐件返工的 MES 原计划净完工量与已确认的 PLAN 逆向回执一致。 */
@Service
@RequiredArgsConstructor
public class MesPieceReworkPlanInverse {

    private final MesApsSourceQuantityEventMapper quantityEvents;

    /**
     * 在原异人冲销批准事务中，按不可改写的 PLAN 撤回原号冲回该件的实际计划来源。
     * 冲减原件、原库位退回、报工冲销和批准回执缺一时，数据库拒绝提交。
     */
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public void apply(MesTaskReportEntity report, Long reverseRequestId, String planWithdrawalRequestId) {
        MesQualityGateSourceEvidence.scope();
        if (report == null || report.getId() == null || report.getId() <= 0
                || reverseRequestId == null || reverseRequestId <= 0
                || StrUtil.isBlank(planWithdrawalRequestId)
                || !Objects.equals(report.getTenantId(), TenantContextHolder.getTenantId())
                || !Objects.equals(report.getFactoryCode(), FactoryContextHolder.getFactoryCode())) {
            throw new CheckedException("逐件返工计划冲减须绑定当前组织实际报工、冲销审批和 PLAN 原回执");
        }
        if (!quantityEvents.piecePlanInverseInstalled()) {
            throw new CheckedException("逐件返工本地计划冲减结构未就绪，请完成数据库升级");
        }
        Integer applied = quantityEvents.applyPiecePlanInverse(report.getTenantId(), report.getFactoryCode(),
                report.getId(), reverseRequestId, planWithdrawalRequestId);
        if (!Integer.valueOf(1).equals(applied)) {
            throw new CheckedException("本次逐件返工计划冲减原件未保存，报工冲销未完成");
        }
    }
}
