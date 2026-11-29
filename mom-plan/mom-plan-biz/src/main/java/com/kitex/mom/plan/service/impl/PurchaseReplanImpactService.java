package com.kitex.mom.plan.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.plan.agent.service.PlanAgentActualScopeAccess;
import com.kitex.mom.plan.entity.PlnAutomationEventEntity;
import com.kitex.mom.plan.entity.PlnAutomationEventOperationEntity;
import com.kitex.mom.plan.entity.PlnSchedulingScenarioEntity;
import com.kitex.mom.plan.entity.PlnSchedulingTaskEntity;
import com.kitex.mom.plan.entity.PlnShortageReplanCaseEntity;
import com.kitex.mom.plan.mapper.PlnAutomationEventMapper;
import com.kitex.mom.plan.mapper.PlnAutomationEventOperationMapper;
import com.kitex.mom.plan.mapper.PlnSchedulingScenarioMapper;
import com.kitex.mom.plan.mapper.PlnSchedulingTaskMapper;
import com.kitex.mom.plan.mapper.PlnShortageReplanCaseMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 按采购侧收件回执读取 PLAN 的处理结果及原候选。查询不会发起新一轮求解。 */
@Service
@RequiredArgsConstructor
public class PurchaseReplanImpactService {
    private final PlanAgentActualScopeAccess access;
    private final PlnAutomationEventMapper events;
    private final PlnAutomationEventOperationMapper operations;
    private final PlnSchedulingScenarioMapper scenarios;
    private final PlnShortageReplanCaseMapper cases;
    private final PlnSchedulingTaskMapper tasks;
    private final ObjectMapper json;

    /** 核对两个系统共享的事件标识和源事实指纹，防止把后一次供应商承诺的结果归给前一次。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Impact read(Long inboxId, String eventId, String eventNo, String sourceFingerprint) {
        String factory = FactoryContextHolder.getFactoryCode();
        access.require(factory, "read");
        Long tenant = TenantContextHolder.getTenantId();
        PlnAutomationEventEntity event = events.selectOne(new LambdaQueryWrapper<PlnAutomationEventEntity>()
                .eq(PlnAutomationEventEntity::getTenantId, tenant).eq(PlnAutomationEventEntity::getFactoryCode, factory)
                .eq(PlnAutomationEventEntity::getSourceSystem, "PMS")
                .eq(PlnAutomationEventEntity::getEventType, "MATERIAL_SHORTAGE_CHANGED")
                .eq(PlnAutomationEventEntity::getAggregateType, "PMS_PLAN")
                .eq(PlnAutomationEventEntity::getId, inboxId).eq(PlnAutomationEventEntity::getEventNo, eventNo)
                .eq(PlnAutomationEventEntity::getEventId, eventId));
        require(event != null, "当前工厂找不到该采购收件");
        JsonNode payload;
        try {
            payload = json.readTree(event.getPayloadJson());
        } catch (Exception ex) {
            throw new CheckedException("采购来件内容无法读取");
        }
        require(payload != null && payload.isObject() && sourceFingerprint.matches("[a-f0-9]{64}")
                        && sourceFingerprint.equals(payload.path("sourceFingerprint").asText())
                        && Objects.equals(event.getAggregateId(), payload.path("pmsPlanNo").asText())
                        && !payload.path("materialCode").asText("").isBlank()
                        && !payload.path("planDemandNo").asText("").isBlank(),
                "采购来件与原承诺不符");
        boolean partial = false;
        var result = new GroupResults(List.of(), List.of());
        if ("SUCCEEDED".equals(event.getStatus())) {
            String type = event.getTargetType();
            if ("SHORTAGE_REPLAN_SCENARIO".equals(type) || "SHORTAGE_REPLAN_SCENARIO_BATCH".equals(type)) {
                require(event.getTargetId() != null && event.getTargetId() > 0 && event.getTargetNo() != null
                        && !event.getTargetNo().isBlank(), "重排情景缺失");
                List<Long> ids = List.of(event.getTargetId());
                if ("SHORTAGE_REPLAN_SCENARIO_BATCH".equals(type)) {
                    var success = operations.selectOne(new LambdaQueryWrapper<PlnAutomationEventOperationEntity>()
                            .eq(PlnAutomationEventOperationEntity::getTenantId, tenant)
                            .eq(PlnAutomationEventOperationEntity::getFactoryCode, factory)
                            .eq(PlnAutomationEventOperationEntity::getEventId, inboxId)
                            .eq(PlnAutomationEventOperationEntity::getOperationType, "PROCESS_SUCCESS")
                            .eq(PlnAutomationEventOperationEntity::getRequestId, "SUCCESS:" + eventNo + ':' + event.getAttemptCount()));
                    require(success != null, "批次重排缺少成功履历");
                    ids = PurchaseReplanTargets.read(event.getTargetId(), success.getContent());
                    if (ids.size() == 1) {
                        var legacy = PurchaseReplanTargets.legacy(event.getTargetNo(), success.getContent());
                        if (legacy.names().size() > 1) {
                            ids = legacyIds(event, legacy.names());
                        }
                        partial = legacy.partial();
                    }
                }
                result = candidates(event, ids, payload.path("materialCode").asText());
            } else {
                require("PMS_COMMITMENT_IMPACT_ASSESSMENT".equals(type) && event.getTargetId() == null,
                        "该采购事件的评估结果待核对");
            }
        }
        return new Impact(inboxId.toString(), tenant.toString(), factory, eventId, eventNo, sourceFingerprint,
                event.getStatus(), event.getAggregateId(), payload.path("planDemandNo").asText(),
                payload.path("materialCode").asText(), payload.path("expectedSupplyTime").asText(),
                event.getCompletedTime(), "SUCCEEDED".equals(event.getStatus()) ? event.getResultSummary() : event.getLastErrorMessage(),
                partial, result.candidates(), result.decisions());
    }

    /** 兼容历史摘要里的情景编号。只接受当前工厂和原触发类型下的唯一业务号，保留原回执顺序。 */
    private List<Long> legacyIds(PlnAutomationEventEntity event, List<String> names) {
        var matches = scenarios.selectList(new LambdaQueryWrapper<PlnSchedulingScenarioEntity>()
                .eq(PlnSchedulingScenarioEntity::getTenantId, event.getTenantId())
                .eq(PlnSchedulingScenarioEntity::getFactoryCode, event.getFactoryCode())
                .eq(PlnSchedulingScenarioEntity::getTriggerType, "SHORTAGE_LOCAL_REPLAN")
                .in(PlnSchedulingScenarioEntity::getScenarioNo, names));
        var byNo = matches.stream().collect(Collectors.groupingBy(PlnSchedulingScenarioEntity::getScenarioNo));
        require(names.stream().allMatch(no -> byNo.containsKey(no) && byNo.get(no).size() == 1),
                "历史收件中的情景编号未能唯一定位");
        List<Long> ids = names.stream().map(no -> byNo.get(no).get(0).getId()).toList();
        require(Objects.equals(ids.get(0), event.getTargetId()), "历史首组情景与收件主键不一致");
        return ids;
    }

    /** 三次批量读取原情景、候选及求解任务，同一快照内核对所属 MRP 和冻结的来源事件。 */
    private GroupResults candidates(PlnAutomationEventEntity event, List<Long> ids, String material) {
        Long tenant = event.getTenantId();
        String factory = event.getFactoryCode();
        var headers = scenarios.selectList(new LambdaQueryWrapper<PlnSchedulingScenarioEntity>()
                .eq(PlnSchedulingScenarioEntity::getTenantId, tenant).eq(PlnSchedulingScenarioEntity::getFactoryCode, factory)
                .eq(PlnSchedulingScenarioEntity::getTriggerType, "SHORTAGE_LOCAL_REPLAN").in(PlnSchedulingScenarioEntity::getId, ids))
                .stream().collect(Collectors.toMap(PlnSchedulingScenarioEntity::getId, Function.identity()));
        require(headers.size() == ids.size() && Objects.equals(headers.get(ids.get(0)).getScenarioNo(), event.getTargetNo()),
                "采购事件引用的重排情景未能全部核实");
        var rows = cases.selectList(new LambdaQueryWrapper<PlnShortageReplanCaseEntity>()
                .eq(PlnShortageReplanCaseEntity::getTenantId, tenant).eq(PlnShortageReplanCaseEntity::getFactoryCode, factory)
                .in(PlnShortageReplanCaseEntity::getScenarioId, ids).orderByAsc(PlnShortageReplanCaseEntity::getId));
        var byScenario = rows.stream().collect(Collectors.groupingBy(PlnShortageReplanCaseEntity::getScenarioId));
        for (Long id : ids) {
            var group = byScenario.getOrDefault(id, List.of());
            require(!group.isEmpty() && Objects.equals(headers.get(id).getCandidateCount(), group.size()),
                    "原重排情景的候选清单不完整");
        }
        var taskMap = tasks.selectList(new LambdaQueryWrapper<PlnSchedulingTaskEntity>()
                .eq(PlnSchedulingTaskEntity::getTenantId, tenant).eq(PlnSchedulingTaskEntity::getFactoryCode, factory)
                .in(PlnSchedulingTaskEntity::getId, rows.stream().map(PlnShortageReplanCaseEntity::getProposalTaskId).toList()))
                .stream().collect(Collectors.toMap(PlnSchedulingTaskEntity::getId, Function.identity()));
        var candidates = rows.stream().map(row -> candidate(event, material, headers.get(row.getScenarioId()), row, taskMap)).toList();
        LocalDateTime now = LocalDateTime.now();
        var decisions = ids.stream().map(id -> PurchaseReplanDecision.from(headers.get(id), byScenario.get(id), taskMap, now)).toList();
        return new GroupResults(candidates, decisions);
    }

    /** 明细和选案结论共用同一事务快照，避免出现发布完成但候选仍待选的组合。 */
    private record GroupResults(List<Candidate> candidates, List<PurchaseReplanDecision> decisions) {
    }

    private Candidate candidate(PlnAutomationEventEntity event, String material, PlnSchedulingScenarioEntity header,
                                PlnShortageReplanCaseEntity row, Map<Long, PlnSchedulingTaskEntity> taskMap) {
        var task = taskMap.get(row.getProposalTaskId());
        require(row.getMrpId() != null && row.getIssueId() != null && material.equals(row.getMaterialCode())
                        && ("AUTO:" + event.getEventNo() + ':' + row.getMrpId()).equals(header.getRequestId())
                        && task != null && Objects.equals(task.getScenarioId(), header.getId())
                        && (header.getRequestId() + ':' + task.getCandidateCode()).equals(row.getRequestId()),
                "候选的来源计划或求解任务与采购收件不符");
        String version = PlnApsReplanAdapterImpl.version(row.getUpdateTime(), row.getCreateTime(), row.getStatus());
        Long delayMinutes = row.getOriginalCompletionTime() == null || row.getProposedCompletionTime() == null ? null
                : Math.max(0L, Duration.between(row.getOriginalCompletionTime(), row.getProposedCompletionTime()).toMinutes());
        return new Candidate(row.getId().toString(), row.getCaseNo(), version, header.getScenarioNo(), row.getIssueNo(),
                task.getCandidateName(), task.getCandidateFeasible(), effectiveStatus(row), row.getOriginalCompletionTime(),
                row.getProposedCompletionTime(), row.getMovedOperationCount(), row.getDeliveryRisk(),
                task.getCandidateRank(), delayMinutes, row.getMaxDelayMinutes());
    }

    /** 到期时按求解窗口标记待选方案，无需借分页查询刷新状态或写库。 */
    private String effectiveStatus(PlnShortageReplanCaseEntity row) {
        if ("PROPOSED".equals(row.getStatus()) && row.getExpiresTime() != null
                && !row.getExpiresTime().isAfter(LocalDateTime.now())) {
            return "EXPIRED";
        }
        return row.getStatus();
    }

    private static void require(boolean valid, String message) {
        if (!valid) {
            throw new CheckedException(message);
        }
    }

    /**
     * @param inboxId PLAN 收件主键，按字符串传递
     * @param tenantId 收件所属租户
     * @param factoryCode 收件工厂
     * @param eventId PMS 投递时的来源事件标识
     * @param eventNo PLAN 收件业务编号
     * @param sourceFingerprint 原采购事实摘要
     * @param status 收件当前执行状态
     * @param purchasePlanNo 原采购计划号
     * @param demandNo 生产需求号
     * @param materialCode 缺料物料编码
     * @param expectedSupplyTime 本次事件预计齐料时间
     * @param completedTime 事件处理完成时间，待处理时为空
     * @param message PLAN 处理结论或最近失败原因
     * @param partial 历史收件是否只能追溯部分候选组
     * @param candidates 原事件生成的可核实候选
     * @param decisions 各组原选案、发布及预计完工变化
     */
    public record Impact(String inboxId, String tenantId, String factoryCode, String eventId, String eventNo,
                         String sourceFingerprint, String status, String purchasePlanNo, String demandNo,
                         String materialCode, String expectedSupplyTime, LocalDateTime completedTime, String message,
                         boolean partial, List<Candidate> candidates, List<PurchaseReplanDecision> decisions) {
    }

    /**
     * @param id 缺料重排候选主键
     * @param caseNo 缺料重排候选号
     * @param sourceVersion APS 建案时须再次匹配的原候选业务版本
     * @param scenarioNo 求解情景编号，同组候选互斥
     * @param issueNo 对应的生产计划号
     * @param strategy 求解任务的策略名称
     * @param feasible 求解结果是否满足硬约束
     * @param status 候选所处业务状态，含有效期判断
     * @param originalFinish 调整前预计完工时间
     * @param proposedFinish 调整后预计完工时间
     * @param movedOperations 调整涉及的工序数
     * @param deliveryRisk 调整后交期风险等级
     * @param rank 原次求解在同一组内的排序
     * @param delayMinutes 相对原完工的延期分钟数，提前或持平为零，缺时间为空
     * @param allowedDelayMinutes 本次预演允许延后的最大分钟数
     */
    public record Candidate(String id, String caseNo, String sourceVersion, String scenarioNo, String issueNo, String strategy,
                            Boolean feasible, String status, LocalDateTime originalFinish, LocalDateTime proposedFinish,
                            Integer movedOperations, String deliveryRisk, Integer rank, Long delayMinutes, Integer allowedDelayMinutes) {
    }
}
