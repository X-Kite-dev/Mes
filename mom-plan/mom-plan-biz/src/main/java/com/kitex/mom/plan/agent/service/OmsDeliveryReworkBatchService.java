package com.kitex.mom.plan.agent.service;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.agent.dto.MesReworkPlanPage;
import com.kitex.mom.mes.api.feign.RemoteMesTaskService;
import com.kitex.mom.plan.agent.mapper.OmsProductionScopeOwnershipMapper;
import com.kitex.mom.plan.mapper.OmsOrderBaseTrackMapper;
import com.kitex.mom.plan.mapper.OmsOrderDetailsMapper;
import com.kitex.mom.plan.mapper.PlnIssueMapper;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/** 从已查看的交付行追溯返工现场明细。每次翻页均重新检查业务归属和实际工厂。 */
@Service
@RequiredArgsConstructor
public class OmsDeliveryReworkBatchService {
    private final PlanAgentActualScopeAccess scope;
    private final OmsProductionScopeOwnershipMapper ownership;
    private final OmsOrderBaseTrackMapper tracks;
    private final OmsOrderDetailsMapper lines;
    private final OmsDeliveryReworkAssessment assessment;
    private final PlnIssueMapper plans;
    private final RemoteMesTaskService mes;

    /**
     * @param tenantId 原调查的租户
     * @param factoryCode 原调查的工厂
     * @param trackId 销售订单跟踪主键
     * @param orderCode 原销售订单号
     * @param lineId 原订单交付行
     * @param planId 成品生产计划主键
     * @param planNo 生产计划号
     * @param productCode 交付行产品编码
     * @param before 更早一页的排他分录游标，首页为空
     */
    public record Query(@NotNull @Positive Long tenantId, @NotBlank @Size(max = 100) String factoryCode,
            @NotNull @Positive Long trackId, @NotBlank @Size(max = 200) String orderCode,
            @NotNull @Positive Long lineId, @NotNull @Positive Long planId, @NotBlank @Size(max = 100) String planNo,
            @NotBlank @Size(max = 200) String productCode, @Positive Long before) {}

    /** @param trackId 实际订单跟踪主键
     * @param orderCode 实际订单号
     * @param lineId 实际交付行
     * @param ledger MES 回读的原计划数量分录页，包含组织及计划身份
     */
    public record Page(String trackId, String orderCode, String lineId, MesReworkPlanPage ledger) {}

    /** 先以同一 PLAN 快照核对归属，再以当前登录身份向 MES 回读。来源变化时须重采原调查。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page read(Query q) {
        scope.require(q.factoryCode(), "read");
        Long tenant = TenantContextHolder.getTenantId();
        require(q.tenantId().equals(tenant) && ownership.countSafeOwner(tenant, q.factoryCode(), q.orderCode()) == 1);
        var track = tracks.selectById(q.trackId());
        var line = lines.selectById(q.lineId());
        require(track != null && tenant.equals(track.getTenantId()) && q.orderCode().equals(track.getOrderCode())
                && q.factoryCode().equals(track.getFactoryCode()) && line != null && q.orderCode().equals(line.getOrderCode())
                && q.factoryCode().equals(line.getFactoryCode()) && q.productCode().equals(line.getProductCode()));
        var plan = plans.selectById(q.planId());
        require(plan != null && tenant.equals(plan.getTenantId()) && q.factoryCode().equals(plan.getFactoryCode())
                && q.planNo().equals(plan.getIssueNo()) && q.productCode().equals(plan.getProductCode())
                && StringUtils.hasText(plan.getSourceDemandNo())
                && plans.feedbackOwnerIsUnique(tenant, q.factoryCode(), q.planNo()));
        require(assessment.sameDemand(line, plan.getSourceDemandNo()));
        var reply = mes.reworkPlan(new MesReworkPlanPage.Query(q.factoryCode(), q.planId(), q.planNo(), q.productCode(), q.before()));
        if (reply == null || !reply.isOk() || reply.getData() == null) {
            throw new CheckedException("车间返工分录暂不可读，请稍后重试");
        }
        var ledger = reply.getData();
        require(tenant.toString().equals(ledger.tenantId()) && q.factoryCode().equals(ledger.factoryCode())
                && q.planId().toString().equals(ledger.planId()) && q.planNo().equals(ledger.planNo())
                && q.productCode().equals(ledger.productCode()) && ledger.rows() != null && ledger.rows().size() <= 6);
        return new Page(track.getId().toString(), track.getOrderCode(), line.getId().toString(), ledger);
    }

    private static void require(boolean valid) {
        if (!valid) {
            throw new CheckedException("订单行或原计划归属待核，请重新取证");
        }
    }
}
