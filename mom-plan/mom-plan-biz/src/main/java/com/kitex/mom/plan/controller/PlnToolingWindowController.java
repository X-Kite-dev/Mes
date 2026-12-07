package com.kitex.mom.plan.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.plan.service.impl.PlnToolingWindowService;
import com.kitex.mom.plan.vo.PlnToolingWindowReview;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 从 APS 原工序读取工装寿命及开工前的候选换装时段。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/plnScheduling/tasks/{taskId}/operations/{operationId}/tooling-window")
public class PlnToolingWindowController {
    private final PlnToolingWindowService service;

    /** 查看当前工厂指定排程和实物的换装机会，时长由本次研判的经办人指定。 */
    @Operation(summary = "核对工装寿命及换装窗口")
    @PreAuthorize("@pms.hasPermission('plan_plnSchedulingRule_view')")
    @GetMapping
    public R<PlnToolingWindowReview> review(@PathVariable Long taskId, @PathVariable Long operationId,
            @RequestParam String toolingCode, @RequestParam int minutes) {
        return R.ok(service.review(taskId, operationId, toolingCode, minutes));
    }
}
