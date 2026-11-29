package com.kitex.mom.qms.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.qms.dto.*;
import com.kitex.mom.qms.service.impl.QmsProcedureDispositionService;

import lombok.RequiredArgsConstructor;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** 按原工序质检任务核处置依据、原报工来源和已提交的处置回执。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/inspection/procedure/disposition")
public class QmsProcedureDispositionController {
    private final QmsProcedureDispositionService service;

    @GetMapping("/{taskId}/basis")
    @PreAuthorize("@pms.hasPermission('procedureTask:handle')")
    public R<QmsProcedureDispositionBasisDTO> basis(@PathVariable Long taskId) {
        return R.ok(service.basis(taskId));
    }

    /** 从 MES 原报工回看本次送检及累计处置量。要求同时具备任务查看与处置权限。 */
    @GetMapping("/{taskId}/report-basis")
    @PreAuthorize("@pms.hasPermission('procedureTask:show') and @pms.hasPermission('procedureTask:handle')")
    public R<QmsProcedureDispositionBasisDTO.FromReport> reportBasis(@PathVariable Long taskId,
            @RequestParam String sourceRequestId) {
        return R.ok(service.reportBasis(taskId, sourceRequestId));
    }

    @GetMapping("/{taskId}/requests/{requestId}")
    @PreAuthorize("@pms.hasPermission('procedureTask:handle')")
    public R<QmsProcedureDispositionReceiptDTO> receipt(
            @PathVariable Long taskId,
            @PathVariable String requestId,
            @RequestParam(required = false) Long expectedEventId,
            @RequestParam(required = false) String expectedFingerprint) {
        return R.ok(service.lookup(taskId, requestId, expectedEventId, expectedFingerprint));
    }
}
