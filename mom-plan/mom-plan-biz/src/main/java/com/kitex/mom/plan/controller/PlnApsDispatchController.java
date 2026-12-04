package com.kitex.mom.plan.controller;

import com.kitex.common.core.util.R;
import com.kitex.common.log.annotation.SysLog;
import com.kitex.mom.plan.dto.PlnApsInboundFeedbackDTO;
import com.kitex.mom.plan.dto.PlnApsMesDispatchDTO;
import com.kitex.mom.plan.service.PlnApsDispatchService;
import com.kitex.mom.plan.service.impl.PlnApsInboundFeedbackService;
import com.kitex.mom.plan.task.PlnApsMesDispatchWorker;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/**
 * 智能 APS 到 MES 的下达状态、立即发送和人工重试接口。
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/plnApsDispatch")
@Tag(name = "智能APS下达MES")
@SecurityRequirement(name = HttpHeaders.AUTHORIZATION)
public class PlnApsDispatchController {

    private final PlnApsDispatchService dispatchService;
    private final PlnApsInboundFeedbackService inboundFeedback;
    private final PlnApsMesDispatchWorker worker;

    /** 查询当前实名工厂内指定下达原单及接单回执，两个编号只选其一。 */
    @GetMapping("/original")
    @Operation(summary = "按A3发布请求号或MES下达单号核对原单")
    @PreAuthorize("@pms.hasPermission('plan_plnSchedulingRule_view')")
    public R<PlnApsMesDispatchDTO.OriginalDispatch> original(@RequestParam(required = false) String publishRequestId,
            @RequestParam(required = false) Long outboxId) {
        return R.ok(dispatchService.readOriginal(publishRequestId, outboxId));
    }

    /** 查询原发布中所选计划的成品回写，由服务端核对实际工厂和原接单范围。 */
    @GetMapping("/original/inbound-feedback")
    @Operation(summary = "按原发布下达单和来源计划核对 PLAN 成品回写")
    @PreAuthorize("@pms.hasPermission('plan_plnSchedulingRule_view') && @pms.hasPermission('pln_plnIssue_view')")
    public R<PlnApsInboundFeedbackDTO> inboundFeedback(@RequestParam Long outboxId, @RequestParam Long issueId) {
        return R.ok(inboundFeedback.read(outboxId, issueId));
    }

    @GetMapping("/case/{caseId}")
    @Operation(summary = "查询APS案件MES下达与逐项回执")
    @PreAuthorize("@pms.hasPermission('plan_plnSchedulingRule_view')")
    public R<PlnApsMesDispatchDTO.DispatchView> detail(@PathVariable Long caseId) {
        return R.ok(dispatchService.detail(caseId));
    }

    @PostMapping("/{outboxId}/process")
    @Operation(summary = "立即处理一条APS到MES下达任务")
    @SysLog("立即处理智能APS下达MES")
    @PreAuthorize("@pms.hasPermission('plan_apsDispatch_retry')")
    public R<PlnApsMesDispatchDTO.DispatchView> process(@PathVariable Long outboxId) {
        return R.ok(worker.process(outboxId));
    }

    @PostMapping("/case/{caseId}/retry")
    @Operation(summary = "人工确认后重新入队失败的MES下达任务")
    @SysLog("重试智能APS下达MES")
    @PreAuthorize("@pms.hasPermission('plan_apsDispatch_retry')")
    public R<PlnApsMesDispatchDTO.DispatchView> retry(
            @PathVariable Long caseId, @RequestBody PlnApsMesDispatchDTO.RetryCommand command) {
        return R.ok(dispatchService.retry(caseId, command == null ? null : command.getReason()));
    }

    /** 按计划员确认的原单和轮次办理，工作器已推进时由服务端拒绝旧确认。 */
    @PostMapping("/case/{caseId}/outbox/{outboxId}/retry")
    @Operation(summary = "按原下达单和已核对的失败轮次重新入队")
    @SysLog("按原单重试智能APS下达MES")
    @PreAuthorize("@pms.hasPermission('plan_apsDispatch_retry')")
    public R<PlnApsMesDispatchDTO.DispatchView> retryConfirmed(@PathVariable Long caseId,
            @PathVariable Long outboxId, @RequestBody PlnApsMesDispatchDTO.ConfirmedRetryCommand command) {
        return R.ok(dispatchService.retryConfirmed(caseId, outboxId, command));
    }
}
