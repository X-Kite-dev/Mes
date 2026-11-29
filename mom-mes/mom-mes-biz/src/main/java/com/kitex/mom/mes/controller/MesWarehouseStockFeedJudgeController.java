package com.kitex.mom.mes.controller;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.kitex.common.core.util.R;
import com.kitex.common.log.annotation.SysLog;
import com.kitex.mom.mes.dto.MesMaterialReturnWithdrawDTO;
import com.kitex.mom.mes.dto.MesMaterialReturnActionDTO;
import com.kitex.mom.mes.dto.MesWarehouseFeedDTO;
import com.kitex.mom.mes.dto.MesWarehouseFeedJudgeDTO;
import com.kitex.mom.mes.entity.MesWarehouseStockFeedJudgeEntity;
import com.kitex.mom.mes.service.MesWarehouseStockFeedJudgeService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/**
 * 线边余料申请、异岗审核、WMS通知和永久履历入口。
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesWarehouseStockFeedJudge")
@Tag(description = "mesWarehouseStockFeedJudge", name = "线边余料受控退库")
@SecurityRequirement(name = HttpHeaders.AUTHORIZATION)
public class MesWarehouseStockFeedJudgeController {

    private final MesWarehouseStockFeedJudgeService service;

    @Operation(summary = "取得退料审核的实名上下文")
    @GetMapping("/review-context")
    @PreAuthorize("@pms.hasPermission('stockFeedJudge:judge')")
    public R<MesMaterialReturnActionDTO.Context> reviewContext() { return R.ok(service.reviewContext()); }

    @Operation(summary = "核对本人的原审核永久操作")
    @GetMapping("/review/{requestId}/receipt")
    @PreAuthorize("@pms.hasPermission('stockFeedJudge:judge')")
    public R<MesMaterialReturnActionDTO.Receipt> reviewReceipt(@PathVariable String requestId) {
        return R.ok(service.reviewReceipt(requestId));
    }

    @Operation(summary = "取得退料撤回的实名上下文")
    @GetMapping("/withdraw-context")
    @PreAuthorize("@pms.hasPermission('stockFeedJudge:submit')")
    public R<MesMaterialReturnActionDTO.Context> withdrawContext() { return R.ok(service.withdrawContext()); }

    @Operation(summary = "核对本人的原撤回永久操作")
    @GetMapping("/withdraw/{requestId}/receipt")
    @PreAuthorize("@pms.hasPermission('stockFeedJudge:submit')")
    public R<MesMaterialReturnActionDTO.Receipt> withdrawReceipt(@PathVariable String requestId) {
        return R.ok(service.withdrawReceipt(requestId));
    }

    @Operation(summary = "取得本人退料提交的实名上下文")
    @GetMapping("/submission-context")
    @PreAuthorize("@pms.hasPermission('stockFeedJudge:submit')")
    public R<MesWarehouseFeedDTO.SubmissionContext> submissionContext() {
        return R.ok(service.submissionContext());
    }

    @Operation(summary = "按原请求号查询本人的退料申请")
    @GetMapping("/submission/{requestId}")
    @PreAuthorize("@pms.hasPermission('stockFeedJudge:submit')")
    public R<MesWarehouseFeedDTO.Submission> submissionReceipt(@PathVariable String requestId) {
        return R.ok(service.submissionReceipt(requestId));
    }

    @Operation(summary = "受控退料申请分页")
    @GetMapping("/page")
    @PreAuthorize("@pms.hasPermission('stockFeedJudge:show')")
    public R<IPage<MesWarehouseStockFeedJudgeEntity>> page(Page<MesWarehouseStockFeedJudgeEntity> page,
                                                           MesWarehouseStockFeedJudgeEntity query) {
        return R.ok(service.pageRequests(page, query));
    }

    /** 从已确认的生产工单核对退料及仓库实收，分页总数只包含同一工单。 */
    @Operation(summary = "按准确生产工单分页查询退料原单")
    @GetMapping("/work-order/page")
    @PreAuthorize("@pms.hasPermission('stockFeedJudge:show') && @pms.hasPermission('mesTask:show')")
    public R<IPage<MesWarehouseStockFeedJudgeEntity>> workOrderPage(
            Page<MesWarehouseStockFeedJudgeEntity> page, MesWarehouseStockFeedJudgeEntity query) {
        return R.ok(service.pageForWorkOrder(page, query));
    }

    @Operation(summary = "预览精确线边库存的退料资格")
    @PostMapping("/preview")
    @PreAuthorize("@pms.hasPermission('stockFeedJudge:submit')")
    public R<MesWarehouseFeedDTO.Evidence> preview(@RequestBody MesWarehouseFeedDTO source) {
        return R.ok(service.preview(source));
    }

    @Operation(summary = "查看退料申请、当前事实和不可变履历")
    @GetMapping("/{id}")
    @PreAuthorize("@pms.hasPermission('stockFeedJudge:show')")
    public R<MesWarehouseFeedDTO.Detail> detail(@PathVariable Long id) {
        return R.ok(service.detail(id));
    }

    /** 供工单详情与退料审核台按同一原申请核对线边实扣。 */
    @Operation(summary = "分页核对原退料申请的实际线边转出")
    @GetMapping("/{id}/outbounds")
    @PreAuthorize("@pms.hasPermission('stockFeedJudge:show')")
    public R<IPage<MesWarehouseFeedDTO.OutboundLine>> outboundLines(@PathVariable Long id,
            @RequestParam(defaultValue = "1") long current, @RequestParam(defaultValue = "10") long size) {
        return R.ok(service.outboundLines(id, current, size));
    }

    @Operation(summary = "提交线边余料退库申请")
    @SysLog("提交线边余料退库申请")
    @PostMapping("/submit")
    @PreAuthorize("@pms.hasPermission('stockFeedJudge:submit')")
    public R<MesWarehouseStockFeedJudgeEntity> submit(@RequestBody MesWarehouseFeedDTO command) {
        return R.ok(service.submitReturnMaterial(command));
    }

    @Operation(summary = "异岗批准或驳回退料申请")
    @SysLog("审核线边余料退库申请")
    @PostMapping("/judge")
    @PreAuthorize("@pms.hasPermission('stockFeedJudge:judge')")
    public R<MesWarehouseStockFeedJudgeEntity> judge(@RequestBody MesWarehouseFeedJudgeDTO command) {
        return R.ok(service.judge(command));
    }

    @Operation(summary = "原申请人撤回待审核退料申请")
    @SysLog("撤回线边余料退库申请")
    @PostMapping("/withdraw")
    @PreAuthorize("@pms.hasPermission('stockFeedJudge:submit')")
    public R<MesWarehouseStockFeedJudgeEntity> withdraw(@RequestBody MesMaterialReturnWithdrawDTO command) {
        return R.ok(service.withdraw(command));
    }
}
