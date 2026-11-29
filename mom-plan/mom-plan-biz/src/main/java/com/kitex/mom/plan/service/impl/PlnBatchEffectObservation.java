package com.kitex.mom.plan.service.impl;

import com.kitex.mom.mes.dto.MesApsLocalScheduleDTO;
import com.kitex.mom.mes.dto.MesPlanExecutionEvidenceDTO;
import com.kitex.mom.plan.service.impl.PlnBatchEffectScope.Batch;
import com.kitex.mom.plan.service.impl.PlnBatchEffectScope.Demand;
import com.kitex.mom.plan.service.impl.PlnBatchEffectScope.Share;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;

import static com.kitex.mom.plan.service.impl.PlnBatchEffectScope.check;
import static com.kitex.mom.plan.service.impl.PlnBatchEffectScope.quantity;

/** 将同次 MES 读取的物理工序与来源分配逐笔对到原 APS 批次。 */
final class PlnBatchEffectObservation {
    /**
     * @param issueNo 原来源计划号
     * @param demandQuantity 该计划需求量的十进制原文
     * @param reportedQuantity 该计划所有批次末序已核定报工量，缺证时为空
     * @param dueDate 发布时需求日期，ISO 日期文本
     * @param finishedAt 全部份额足量且对应工单均已完工时的最后完工时间
     * @param status 待接单、执行中、待核、短量结单、交期待核、准时或延期完工
     */
    record SourceResult(String issueNo, String demandQuantity, String reportedQuantity, String dueDate,
                        String finishedAt, String status) {
        /** 节点无法映射时保留已核定数量，撤下无法证明的完工与交期结论。 */
        SourceResult withoutDeliveryEvidence() {
            return new SourceResult(issueNo, demandQuantity, reportedQuantity, dueDate, null, "UNVERIFIED");
        }
    }

    /**
     * @param batchNo 原发布批号
     * @param taskCode 已接单的工单编码，待接单时为空
     * @param taskId 所属 MES 工单精确主键文本
     * @param requestId MES 首次接单请求号
     * @param issueNo 该份额的原计划号
     * @param allocationId MES 侧来源分配行主键文本
     * @param allocatedQuantity 发布计划分给该工单的数量
     * @param reportedQuantity 分给本来源的当前有效报工量，未知时为空
     * @param finishedAt 工单登记的完工时刻
     * @param reportFingerprint 同次读取的末序报工与核定快照指纹
     */
    record Portion(String batchNo, String taskCode, String taskId, String requestId, String issueNo,
                   String allocationId, String allocatedQuantity, String reportedQuantity, String finishedAt,
                   String reportFingerprint) {
    }

    final Map<String, MesApsLocalScheduleDTO.StateBundle> bundles = new LinkedHashMap<>();
    final List<SourceResult> sources = new ArrayList<>();
    final List<Portion> receipts = new ArrayList<>();
    final List<String> gaps = new ArrayList<>();

    /**
     * 校验响应完整范围，缺工单表示尚未接单，缺分配、串批或未知归属均不能参加正式评分。
     * 工序状态按物理批返回，每一份末序报工只归入对应来源一次。
     */
    PlnBatchEffectObservation(PlnBatchEffectScope scope, MesPlanExecutionEvidenceDTO.Evidence response,
                              Long candidate, Long tenant, String factory) {
        check(response != null && Objects.equals(tenant, response.getTenantId()) && Objects.equals(factory, response.getFactoryCode())
                        && candidate.toString().equals(response.getSchedulingTaskId())
                        && response.getBatchOrders() != null && response.getPlans() != null,
                "MES 未返回所选候选、组织及完整批次范围");
        Map<String, MesPlanExecutionEvidenceDTO.BatchOrder> physical = new LinkedHashMap<>();
        Set<String> taskIds = new HashSet<>();
        Set<String> taskCodes = new HashSet<>();
        Set<Long> operationIds = new HashSet<>();
        Set<String> operationCodes = new HashSet<>();
        for (var order : response.getBatchOrders()) {
            Batch batch = scope.batches.get(order.batchNo());
            check(batch != null && batch.id().equals(order.batchId()) && ("PLAN_APS_BATCH:" + batch.id()).equals(order.requestId())
                            && batch.primaryIssue().equals(order.planNo()) && batch.product().equals(order.productCode())
                            && batch.quantity().compareTo(quantity(order.quantity())) == 0
                            && order.taskId() != null && order.taskId().matches("[1-9][0-9]{0,18}") && taskIds.add(order.taskId())
                            && order.taskCode() != null && !order.taskCode().isBlank() && taskCodes.add(order.taskCode())
                            && order.reportFingerprint() != null && order.reportFingerprint().matches("[a-f0-9]{64}")
                            && order.operations() != null && physical.putIfAbsent(order.batchNo(), order) == null,
                    "MES 工单的批次、数量、物料、原接单号或唯一身份与发布依据不符");
            for (var op : order.operations()) {
                check(op != null && order.taskCode().equals(op.getTaskCode()) && op.getProduceTaskId() != null
                                && operationIds.add(op.getProduceTaskId()) && op.getProduceTaskCode() != null
                                && !op.getProduceTaskCode().isBlank() && operationCodes.add(op.getProduceTaskCode()),
                        "批次 " + batch.number() + " 的实际工序存在串单或重复身份");
            }
        }

        Map<String, Map<String, MesPlanExecutionEvidenceDTO.Link>> byIssue = new LinkedHashMap<>();
        Set<Long> allocationIds = new HashSet<>();
        Set<String> incompletePlans = new HashSet<>();
        for (var plan : response.getPlans()) {
            Map<String, MesPlanExecutionEvidenceDTO.Link> links = new LinkedHashMap<>();
            check(plan != null && scope.demands.containsKey(plan.getPlanNo()) && plan.getLinks() != null
                            && plan.getGaps() != null && byIssue.putIfAbsent(plan.getPlanNo(), links) == null,
                    "MES 来源清单与发布计划范围不一致");
            gaps.addAll(plan.getGaps());
            if (!plan.getGaps().isEmpty()) {
                incompletePlans.add(plan.getPlanNo());
            }
            for (var link : plan.getLinks()) {
                check(link != null && "APS_BATCH_ALLOCATION".equals(link.getRelationType())
                                && link.getTaskId() != null && taskIds.contains(link.getTaskId().toString())
                                && link.getAllocationId() != null && allocationIds.add(link.getAllocationId())
                                && links.putIfAbsent(link.getTaskId().toString(), link) == null,
                        "MES 来源份额重复、缺失或未归属当前候选的物理工单");
            }
        }
        check(byIssue.keySet().equals(scope.demands.keySet()), "MES 未完整返回候选的来源计划");
        Map<String, Accumulator> totals = new LinkedHashMap<>();
        for (String no : scope.demands.keySet()) {
            var total = new Accumulator();
            total.known = !incompletePlans.contains(no);
            totals.put(no, total);
        }
        for (Batch batch : scope.batches.values()) {
            var order = physical.get(batch.number());
            var states = new MesApsLocalScheduleDTO.StateBundle().setPlanNo(batch.primaryIssue()).setFactoryCode(factory)
                    .setMesTaskPresent(order != null).setOperations(order == null ? List.of() : order.operations());
            bundles.put(batch.number(), states);
            for (Share share : batch.shares()) {
                var total = totals.get(share.issueNo());
                if (order == null) {
                    total.allReceived = false;
                    total.allFinished = false;
                    receipts.add(new Portion(batch.number(), null, null, null, share.issueNo(), null,
                            share.allocated().toPlainString(), null, null, null));
                    continue;
                }
                // 消费一次后移除；清算结束仍有余行说明 MES 增加了原发布之外的来源。
                var link = byIssue.get(share.issueNo()).remove(order.taskId());
                check(link != null && share.issueId().equals(String.valueOf(link.getSourceIssueId()))
                                && order.taskCode().equals(link.getTaskCode()) && batch.product().equals(link.getProductCode())
                                && share.allocated().compareTo(quantity(link.getSourceQuantity())) == 0,
                        "批次 " + batch.number() + " 缺少计划 " + share.issueNo() + " 的精确来源分配");
                total.add(batch, share, link, gaps);
                receipts.add(new Portion(batch.number(), order.taskCode(), order.taskId(), order.requestId(),
                        share.issueNo(), link.getAllocationId().toString(), share.allocated().toPlainString(),
                        link.getCompletedQuantity(), link.getActualFinishTime(), order.reportFingerprint()));
            }
        }
        check(byIssue.values().stream().allMatch(Map::isEmpty), "MES 返回发布范围以外的来源分配");
        totals.forEach((no, total) -> sources.add(total.result(no, scope.demands.get(no), gaps)));
    }

    /** 归集同一来源的所有批次，以最后一张有关工单的实际完工时刻与原需求日期比较。 */
    private static final class Accumulator {
        BigDecimal reported = BigDecimal.ZERO;
        LocalDateTime lastFinish;
        boolean known = true;
        boolean allFinished = true;
        boolean allReceived = true;
        boolean shortClosed;

        void add(Batch batch, Share share, MesPlanExecutionEvidenceDTO.Link link, List<String> gaps) {
            boolean closed = "FINISH".equals(link.getStatus()) || "CLOSE".equals(link.getStatus());
            if (link.getCompletedQuantity() == null) {
                known = false;
                gaps.add("批次 " + batch.number() + " 的计划 " + share.issueNo() + " 末序报工份额待核定");
            } else {
                BigDecimal amount = quantity(link.getCompletedQuantity());
                check(("DIRECT".equals(link.getQuantityBasis()) || "EXPLICIT".equals(link.getQuantityBasis()))
                                && amount.signum() >= 0 && amount.compareTo(share.allocated()) <= 0,
                        "MES 末序报工缺少核定依据或超过原来源份额");
                reported = reported.add(amount);
                if (closed && amount.compareTo(share.allocated()) != 0) {
                    gaps.add("已结束批次 " + batch.number() + " 的来源 " + share.issueNo() + " 尚未足量");
                    allFinished = false;
                    shortClosed = true;
                }
            }
            if (!closed || link.getActualFinishTime() == null) {
                allFinished = false;
                if (closed) {
                    gaps.add("已结束批次 " + batch.number() + " 缺少工单完工时刻");
                }
            } else {
                LocalDateTime end = LocalDateTime.parse(link.getActualFinishTime());
                if (lastFinish == null || end.isAfter(lastFinish)) {
                    lastFinish = end;
                }
            }
        }

        SourceResult result(String no, Demand demand, List<String> gaps) {
            boolean done = allFinished && known && reported.compareTo(demand.quantity()) == 0 && lastFinish != null;
            String status;
            if (!known) {
                status = "UNVERIFIED";
            } else if (shortClosed) {
                status = "SHORT_CLOSED";
            } else if (!allReceived) {
                status = "WAITING_DISPATCH";
            } else if (!done) {
                status = "IN_PROGRESS";
            } else if (demand.due() == null) {
                gaps.add("已完成的来源计划 " + no + " 缺少发布时的需求日期");
                status = "DUE_UNKNOWN";
            } else {
                status = lastFinish.toLocalDate().isAfter(demand.due()) ? "LATE" : "ON_TIME";
            }
            return new SourceResult(no, demand.quantity().toPlainString(), known ? reported.toPlainString() : null,
                    Objects.toString(demand.due(), null), done ? lastFinish.toString() : null, status);
        }
    }
}
