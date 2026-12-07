package com.kitex.mom.plan.service.impl;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.oms.dto.OmsOrderLifeCycleDTO;
import com.kitex.mom.plan.dto.PlanPieceReworkSuccessorDTO;
import com.kitex.mom.plan.mapper.PlnPieceReworkSuccessorMapper;
import com.kitex.mom.plan.service.PlnIssueService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

/** 确认逐件返工再次完工后，在原 PLAN 下达单的余额锁内记一件。 */
@Service
@RequiredArgsConstructor
public class PlnPieceReworkSuccessorService {

    private final PlnPieceReworkSuccessorMapper successors;
    private final PlnIssueService issues;

    /** 同一正式 MES 原件重投只回读首次本件正向回执。 */
    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public PlanPieceReworkSuccessorDTO.Receipt receive(PlanPieceReworkSuccessorDTO.Command command) {
        Long tenant = TenantContextHolder.getTenantId();
        String factory = FactoryContextHolder.getFactoryCode();
        if (tenant == null || tenant <= 0 || TenantContextHolder.getTenantSkip()
                || Boolean.TRUE.equals(FactoryContextHolder.getFactorySkip())
                || factory == null || factory.isBlank() || command == null
                || !Objects.equals(factory, command.factoryCode())) {
            throw new CheckedException("再次完工入账须匹配实际租户和工厂");
        }
        if (!successors.installed()) {
            throw new CheckedException("再次完工的 PLAN 原件目录尚未部署");
        }
        var source = successors.source(tenant, factory, command.outboxId());
        if (source == null || !Objects.equals(source.outboxId(), command.outboxId())
                || !Objects.equals(source.completionVersion(), command.completionVersion())
                || !Objects.equals(source.planRequestId(), command.planRequestId())) {
            throw new CheckedException("再次完工通知与本厂正式待发原件不一致");
        }
        String receiptId = successors.receiptId(tenant, factory, source);
        if (receiptId == null) {
            if (!Objects.equals(source.issueId(), successors.lockIssue(tenant, factory, source))) {
                throw new CheckedException("再次完工的原 PLAN 下达单已变化，无法按原件入账");
            }
            var callback = new OmsOrderLifeCycleDTO();
            callback.setRequestId(source.callbackRequestId());
            callback.setNo(source.issueNo());
            callback.setProductCode(source.productCode());
            callback.setType("mes");
            callback.setReworkCompletedNum(BigDecimal.ONE);
            if (!Boolean.TRUE.equals(issues.edit(List.of(callback)))) {
                throw new CheckedException("再次完工的计划数量未登记");
            }
            receiptId = successors.receiptId(tenant, factory, source);
            if (receiptId == null) {
                throw new CheckedException("再次完工缺少本次单件的 PLAN 正向回执");
            }
        }
        return new PlanPieceReworkSuccessorDTO.Receipt(source.outboxId().toString(), source.completionVersion(),
                source.planRequestId(), source.callbackRequestId(), receiptId, source.issueNo());
    }
}
