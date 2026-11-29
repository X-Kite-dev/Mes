package com.kitex.mom.plan.controller;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.kitex.common.core.entity.SearchPage;
import com.kitex.common.core.util.R;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.log.annotation.SysLog;
import com.kitex.common.security.annotation.Inner;
import com.kitex.mom.plan.agent.service.PlanAgentActualScopeAccess;
import com.kitex.mom.plan.dto.PlanShortageLocalReplanDTO;
import com.kitex.mom.plan.entity.PlnShortageReplanCaseEntity;
import com.kitex.mom.plan.service.PlnShortageLocalReplanService;
import com.kitex.mom.plan.service.impl.PlnShortageReplanSources;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** 计划员查询原缺料与生产计划、预演工序交期并复核发布的入口。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/plnShortageReplan")
@Tag(name = "缺料工序局部重排")
@SecurityRequirement(name = HttpHeaders.AUTHORIZATION)
public class PlnShortageLocalReplanController {
    private final PlnShortageLocalReplanService service;
    private final PlnShortageReplanSources sources;
    private final PlanAgentActualScopeAccess factoryAccess;

    /** 从当前工厂的缺料行选单。按原主键进入时也可核实该行是否已经齐套。 */
    @GetMapping("/sources/materials")
    @Operation(summary = "查找缺料重排的原 MRP 行")
    @PreAuthorize("@pms.hasPermission('plan_shortageReplan_propose')")
    public R<IPage<PlanShortageLocalReplanDTO.MaterialSource>> materials(@ParameterObject SearchPage page,
            @RequestParam(name = "keyword", required = false) String keyword, @RequestParam(name = "mrpId", required = false) Long mrpId) {
        return R.ok(sources.materials(page, keyword, mrpId));
    }

    /** 取原需求当前供应依据和可用于预演的齐料时刻。 */
    @GetMapping("/sources/{mrpId}/supply")
    @Operation(summary = "读取原缺料行的齐料依据")
    @PreAuthorize("@pms.hasPermission('plan_shortageReplan_propose')")
    public R<PlanShortageLocalReplanDTO.SupplySource> supply(@PathVariable("mrpId") Long mrpId) {
        return R.ok(sources.supply(mrpId));
    }

    /** 按同一来源查可选的正式计划，分页保留所有匹配项。 */
    @GetMapping("/sources/plans")
    @Operation(summary = "查找缺料行关联的锁定计划")
    @PreAuthorize("@pms.hasPermission('plan_shortageReplan_propose')")
    public R<IPage<PlanShortageLocalReplanDTO.IssueSource>> plans(@ParameterObject SearchPage page,
            @RequestParam("mrpId") Long mrpId, @RequestParam(name = "keyword", required = false) String keyword) {
        return R.ok(sources.plans(page, mrpId, keyword));
    }


    /** 从原 MRP 行选择一张拆分或共享的正式执行批。 */
    @GetMapping("/sources/batches")
    @PreAuthorize("@pms.hasPermission('plan_shortageReplan_propose')")
    public R<List<PlnShortageReplanSources.BatchOption>> batches(@RequestParam("mrpId") Long mrpId,
            @RequestParam("issueId") Long issueId) {
        return R.ok(sources.batches(mrpId, issueId));
    }

    /** 读取所选批次的来源份额与 MES 实际工序。 */
    @GetMapping("/sources/batches/{batchId}")
    @PreAuthorize("@pms.hasPermission('plan_shortageReplan_propose')")
    public R<PlnShortageReplanSources.BatchEvidence> batch(@PathVariable("batchId") Long batchId,
            @RequestParam("mrpId") Long mrpId, @RequestParam("issueId") Long issueId,
            @RequestParam("fingerprint") String fingerprint) {
        return R.ok(sources.batchEvidence(mrpId, issueId, batchId, fingerprint));
    }

    @GetMapping("/page")
    @PreAuthorize("@pms.hasPermission('plan_shortageReplan_view')")
    public R<Page<PlnShortageReplanCaseEntity>> page(@ParameterObject SearchPage page,
                                                     @ParameterObject PlanShortageLocalReplanDTO.Query query) {
        return R.ok(service.page(page, query));
    }

    @GetMapping("/{caseId}")
    @PreAuthorize("@pms.hasPermission('plan_shortageReplan_view')")
    public R<PlanShortageLocalReplanDTO.Proposal> detail(@PathVariable Long caseId) {
        return R.ok(service.detail(caseId));
    }

    @GetMapping("/scenario/{scenarioId}")
    @PreAuthorize("@pms.hasPermission('plan_shortageReplan_view')")
    public R<PlanShortageLocalReplanDTO.Scenario> scenario(@PathVariable Long scenarioId) {
        return R.ok(service.scenario(scenarioId));
    }

    @PostMapping("/propose")
    @SysLog("生成缺料工序局部重排方案")
    @PreAuthorize("@pms.hasPermission('plan_shortageReplan_propose')")
    public R<PlanShortageLocalReplanDTO.Scenario> propose(
            @RequestBody PlanShortageLocalReplanDTO.ProposeCommand command) {
        // 岗位按钮权限与当前工厂写权限分别核实，原号重试沿用同一入口。
        factoryAccess.require(FactoryContextHolder.getFactoryCode(), "write");
        return R.ok(service.propose(command));
    }

    @PostMapping("/select")
    @SysLog("选择缺料局部重排候选")
    @PreAuthorize("@pms.hasPermission('plan_shortageReplan_propose')")
    public R<PlanShortageLocalReplanDTO.Scenario> select(
            @RequestBody PlanShortageLocalReplanDTO.SelectCommand command) {
        return R.ok(service.select(command));
    }

    @PostMapping("/publish")
    @SysLog("复核发布缺料工序局部重排")
    @PreAuthorize("@pms.hasPermission('plan_shortageReplan_publish')")
    public R<PlanShortageLocalReplanDTO.PublishReceipt> publish(
            @RequestBody PlanShortageLocalReplanDTO.PublishCommand command) {
        factoryAccess.require(FactoryContextHolder.getFactoryCode(), "write");
        return R.ok(service.publish(command));
    }

    /** 查当前登录复核人的原请求，供回执丢失后只读核对。 */
    @GetMapping("/{caseId}/decision-status")
    @Operation(summary = "核对缺料发布或回退的原请求")
    @PreAuthorize("(#p1 == 'PUBLISH' and @pms.hasPermission('plan_shortageReplan_publish')) "
            + "or (#p1 == 'ROLLBACK' and @pms.hasPermission('plan_shortageReplan_rollback'))")
    public R<PlanShortageLocalReplanDTO.DecisionStatus> decisionStatus(@PathVariable("caseId") Long caseId,
            @RequestParam("action") String action, @RequestParam("requestId") String requestId) {
        factoryAccess.require(FactoryContextHolder.getFactoryCode(), "read");
        return R.ok(service.decisionStatus(caseId, action, requestId));
    }

    @PostMapping("/cancel")
    @SysLog("取消缺料工序局部重排方案")
    @PreAuthorize("@pms.hasPermission('plan_shortageReplan_propose')")
    public R<Boolean> cancel(@RequestBody PlanShortageLocalReplanDTO.CancelCommand command) {
        return R.ok(service.cancel(command));
    }

    @PostMapping("/rollback")
    @SysLog("受控回退缺料工序局部重排")
    @PreAuthorize("@pms.hasPermission('plan_shortageReplan_rollback')")
    public R<PlanShortageLocalReplanDTO.PublishReceipt> rollback(
            @RequestBody PlanShortageLocalReplanDTO.RollbackCommand command) {
        factoryAccess.require(FactoryContextHolder.getFactoryCode(), "write");
        return R.ok(service.rollback(command));
    }

    @Inner
    @GetMapping("/internal/{caseId}")
    @Operation(summary = "Agent读取不可变局部重排方案")
    public R<PlanShortageLocalReplanDTO.Proposal> internalDetail(@PathVariable Long caseId) {
        return R.ok(service.detail(caseId));
    }

    @PostMapping("/agent/publish")
    @Operation(summary = "执行已审批的A3局部重排发布")
    @PreAuthorize("@pms.hasPermission('agent:approval:execute') and @pms.hasPermission('plan_shortageReplan_publish')")
    public R<PlanShortageLocalReplanDTO.PublishReceipt> agentPublish(
            @RequestBody PlanShortageLocalReplanDTO.PublishCommand command) {
        factoryAccess.require(FactoryContextHolder.getFactoryCode(), "write");
        return R.ok(service.publish(command));
    }
}
