package com.kitex.mom.plan.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.plan.service.impl.PurchaseReplanImpactService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 供采购履约和缺料重排工作台核对同一张制造事件回执。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/plnShortageReplan/purchase-event")
public class PurchaseReplanImpactController {
    private final PurchaseReplanImpactService service;

    @Operation(summary = "按采购收件回执查看生产计划影响及候选")
    @GetMapping("/{inboxId}")
    @PreAuthorize("@pms.hasPermission('plan_shortageReplan_view') && @pms.hasPermission('plan_automationEvent_view')")
    public R<PurchaseReplanImpactService.Impact> read(@PathVariable Long inboxId, @RequestParam String eventId,
                                                      @RequestParam String eventNo, @RequestParam String sourceFingerprint) {
        return R.ok(service.read(inboxId, eventId, eventNo, sourceFingerprint));
    }
}
