package com.kitex.mom.mes.agent.service;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.agent.dto.MesReworkPlanPage;
import com.kitex.mom.mes.mapper.MesReworkPlanReviewMapper;
import com.kitex.mom.mes.service.impl.MesActualFactoryAccessService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 交付调查的车间取证只读原数量分录。一次最多返回六张返工单，余量只按同一原单计算。 */
@Service
@RequiredArgsConstructor
public class MesReworkPlanReviewService {
    private final MesActualFactoryAccessService access;
    private final MesReworkPlanReviewMapper ledger;

    /** PLAN 携带当前读者身份，MES 独立核验工厂授权。 */
    public MesReworkPlanPage read(MesReworkPlanPage.Query query) {
        String factory = access.require("read");
        if (!factory.equals(query.factoryCode())) {
            throw new CheckedException("返工调查的工厂已变化");
        }
        Long tenant = TenantContextHolder.getTenantId();
        var capability = ledger.capabilities();
        var rows = ledger.rows(tenant, query, capability);
        return new MesReworkPlanPage(tenant.toString(), factory, query.planId().toString(), query.planNo(),
                query.productCode(), rows.stream().limit(6).toList(), rows.size() > 6);
    }
}
