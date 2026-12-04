package com.kitex.mom.plan.agent.controller;

import com.kitex.common.core.util.R;
import com.kitex.common.security.annotation.Inner;
import com.kitex.mom.oms.agent.dto.OmsDeliveryPromiseDTO;
import com.kitex.mom.plan.agent.service.OmsDeliveryReworkBatchService;
import com.kitex.mom.oms.agent.dto.OmsProductionScopeDTO;
import com.kitex.mom.plan.agent.service.OmsDeliveryPromiseQueryService;
import com.kitex.mom.plan.agent.service.OmsOrderCandidateService;
import com.kitex.mom.plan.agent.service.OmsProductionScopeQueryService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * OMS/PLAN供智能体调用的受控只读查询入口。
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/omsAgentQuery")
public class OmsAgentQueryController {
    private final OmsDeliveryPromiseQueryService service;
    private final OmsProductionScopeQueryService productionScopeService;
    private final OmsDeliveryReworkBatchService reworkBatches;
    private final OmsOrderCandidateService orderCandidates;

    /** 按当前实名工厂读取订单级选项，复用订单跟踪菜单的查看权限。 */
    @PostMapping("/order-candidates")
    @PreAuthorize("@pms.hasPermission('oms_omsOrderBaseTrack_view')")
    public R<OmsOrderCandidateService.CandidatePage> orderCandidates(
            @Valid @RequestBody OmsOrderCandidateService.Query query) {
        return R.ok(orderCandidates.list(query));
    }

    /** 从原调查按订单行和生产计划读取现场返工单，沿用销售跟踪与车间工单的查看权限。 */
    @PostMapping("/rework-batches")
    @PreAuthorize("@pms.hasPermission('oms_omsOrderBaseTrack_view') and @pms.hasPermission('mesTask:show')")
    public R<OmsDeliveryReworkBatchService.Page> reworkBatches(
            @Valid @RequestBody OmsDeliveryReworkBatchService.Query query) {
        return R.ok(reworkBatches.read(query));
    }

    /**
     * 订单生产范围同时受OMS查询权限及MES工单权限约束。
     */
    @Inner(value = false)
    @PostMapping("/internal/production-scope")
    @PreAuthorize("@pms.hasPermission('oms_omsOrderBaseTrack_view')")
    public R<OmsProductionScopeDTO.Evidence> productionScope(
            @Valid @RequestBody OmsProductionScopeDTO.Query query) {
        return R.ok(productionScopeService.query(query));
    }

    @Inner(value = false)
    @PostMapping("/internal/delivery-promise")
    @PreAuthorize("@pms.hasPermission('oms_omsOrderBaseTrack_view')")
    public R<OmsDeliveryPromiseDTO.Evidence> deliveryPromise(
            @Valid @RequestBody OmsDeliveryPromiseDTO.Query query) {
        return R.ok(service.query(query));
    }

}
