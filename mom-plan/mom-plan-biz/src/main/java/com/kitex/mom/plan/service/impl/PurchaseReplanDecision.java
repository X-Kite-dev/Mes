package com.kitex.mom.plan.service.impl;

import com.kitex.mom.plan.entity.PlnSchedulingScenarioEntity;
import com.kitex.mom.plan.entity.PlnSchedulingTaskEntity;
import com.kitex.mom.plan.entity.PlnShortageReplanCaseEntity;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 一次采购来件影响的一组互斥方案的办理结论，按原选案任务和正式发布/回退记录生成。
 * @param scenarioNo 原重排情景编号
 * @param issueNo 来源生产计划号
 * @param stage 待选、已选、已发布、已回退、已取消、已过期或待核对
 * @param caseNo 已核对的最终候选号
 * @param strategy 选案任务上的策略名称
 * @param selectedAt 原情景选案时刻
 * @param publishedAt 正式排程发布时刻，回退后保留
 * @param rolledBackAt 正式回退时刻
 * @param originalFinish 改期前的生产预计完工时间
 * @param selectedFinish 已选方案的预计完工时间
 * @param changeMinutes 从原预计完工到所选方案的有符号分钟差，负数表示提前，缺时间为空
 */
public record PurchaseReplanDecision(String scenarioNo, String issueNo, String stage, String caseNo, String strategy,
                                     LocalDateTime selectedAt, LocalDateTime publishedAt, LocalDateTime rolledBackAt,
                                     LocalDateTime originalFinish, LocalDateTime selectedFinish, Long changeMinutes) {

    /** 调用方已按收件、工厂及 MRP 核过全部成员。选案、发布与回退应分别核实，不能用案件入口推定。 */
    static PurchaseReplanDecision from(PlnSchedulingScenarioEntity header, List<PlnShortageReplanCaseEntity> group,
                                       Map<Long, PlnSchedulingTaskEntity> tasks, LocalDateTime now) {
        var first = group.get(0);
        if (group.stream().anyMatch(row -> !Objects.equals(first.getIssueId(), row.getIssueId())
                || !Objects.equals(first.getIssueNo(), row.getIssueNo()))) {
            return empty(header, null, "UNVERIFIED");
        }
        String issue = first.getIssueNo();
        var marked = group.stream().filter(row -> Boolean.TRUE.equals(tasks.get(row.getProposalTaskId()).getSelectedCandidate())).toList();
        var recorded = group.stream().filter(PurchaseReplanDecision::hasDecisionRecord).toList();
        if (header.getSelectedTaskId() == null && marked.isEmpty() && recorded.isEmpty()) {
            if (header.getSelectedTime() != null || text(header.getSelectionRequestId()) || text(header.getSelectedBy())) {
                return empty(header, issue, "UNVERIFIED");
            }
            String stage = switch (Objects.toString(header.getScenarioStatus(), "")) {
                case "EVALUATED" -> unselectedStage(header, group, now);
                case "CANCELLED" -> group.stream().allMatch(row -> "CANCELLED".equals(row.getStatus())) ? "CANCELLED" : "UNVERIFIED";
                case "EXPIRED" -> "EXPIRED";
                default -> "UNVERIFIED";
            };
            return empty(header, issue, stage);
        }
        if (marked.size() != 1 || recorded.size() != 1 || !Objects.equals(marked.get(0).getId(), recorded.get(0).getId())
                || header.getSelectedTime() == null || !text(header.getSelectionRequestId()) || !text(header.getSelectedBy())
                || !Objects.equals(marked.get(0).getProposalTaskId(), header.getSelectedTaskId())) {
            return empty(header, issue, "UNVERIFIED");
        }
        var row = marked.get(0);
        String stage = stage(header, row);
        if ("UNVERIFIED".equals(stage)) {
            return empty(header, issue, stage);
        }
        // 车间对比以排程表展示的分钟为准，避免跨分钟边界时两个不同的完工时刻显示“不变”。
        Long minutes = row.getOriginalCompletionTime() == null || row.getProposedCompletionTime() == null ? null
                : Duration.between(row.getOriginalCompletionTime().truncatedTo(ChronoUnit.MINUTES),
                        row.getProposedCompletionTime().truncatedTo(ChronoUnit.MINUTES)).toMinutes();
        return new PurchaseReplanDecision(header.getScenarioNo(), issue, stage, row.getCaseNo(),
                tasks.get(row.getProposalTaskId()).getCandidateName(), header.getSelectedTime(), row.getPublishedTime(),
                row.getRolledBackTime(), row.getOriginalCompletionTime(), row.getProposedCompletionTime(), minutes);
    }

    private static boolean hasDecisionRecord(PlnShortageReplanCaseEntity row) {
        return "SELECTED".equals(row.getStatus()) || "PUBLISHED".equals(row.getStatus()) || "ROLLED_BACK".equals(row.getStatus())
                || row.getPublishedTime() != null || text(row.getPublishRequestId()) || text(row.getMesPublishedFingerprint())
                || row.getRolledBackTime() != null || text(row.getRollbackRequestId()) || text(row.getMesRollbackFingerprint());
    }

    /** 旧候选可先于情景头标为过期；无可选窗口时不能提示待选。 */
    private static String unselectedStage(PlnSchedulingScenarioEntity header, List<PlnShortageReplanCaseEntity> group, LocalDateTime now) {
        if (group.stream().anyMatch(row -> !"PROPOSED".equals(row.getStatus()) && !"EXPIRED".equals(row.getStatus()))) {
            return "UNVERIFIED";
        }
        if (header.getExpiresTime() != null && !header.getExpiresTime().isAfter(now)) {
            return "EXPIRED";
        }
        return group.stream().anyMatch(row -> "PROPOSED".equals(row.getStatus())
                && (row.getExpiresTime() == null || row.getExpiresTime().isAfter(now))) ? "UNSELECTED" : "EXPIRED";
    }

    /** 局部重排回退仅更新原候选，情景头仍保留 PUBLISHED，需要同时查两者。 */
    private static String stage(PlnSchedulingScenarioEntity header, PlnShortageReplanCaseEntity row) {
        boolean publishProof = text(row.getPublishRequestId()) && row.getPublishedTime() != null && text(row.getMesPublishedFingerprint());
        boolean rollbackProof = text(row.getRollbackRequestId()) && row.getRolledBackTime() != null && text(row.getMesRollbackFingerprint());
        boolean rollbackStarted = text(row.getRollbackRequestId()) || row.getRolledBackTime() != null || text(row.getMesRollbackFingerprint());
        if ("SELECTED".equals(header.getScenarioStatus()) && "SELECTED".equals(row.getStatus()) && !text(row.getPublishRequestId())
                && row.getPublishedTime() == null && !text(row.getMesPublishedFingerprint()) && !rollbackStarted) {
            return "SELECTED";
        }
        if ("PUBLISHED".equals(header.getScenarioStatus()) && publishProof) {
            if ("ROLLED_BACK".equals(row.getStatus()) && rollbackProof) {
                return "ROLLED_BACK";
            }
            if ("PUBLISHED".equals(row.getStatus()) && !rollbackStarted) {
                return "PUBLISHED";
            }
        }
        return "UNVERIFIED";
    }

    private static boolean text(String value) {
        return value != null && !value.isBlank();
    }

    private static PurchaseReplanDecision empty(PlnSchedulingScenarioEntity header, String issue, String stage) {
        return new PurchaseReplanDecision(header.getScenarioNo(), issue, stage, null, null, null, null, null, null, null, null);
    }
}
