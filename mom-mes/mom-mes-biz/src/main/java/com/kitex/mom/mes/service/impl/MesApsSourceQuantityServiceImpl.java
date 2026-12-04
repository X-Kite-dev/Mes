package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mdm.enums.MaterialInboundAllocationMode;
import com.kitex.mom.mes.entity.MesApsBatchAllocationEntity;
import com.kitex.mom.mes.entity.MesApsSourceQuantityEventEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.entity.MesTaskReportUnqualifiedEntity;
import com.kitex.mom.mes.enums.MesSourceQuantityKind;
import com.kitex.mom.mes.mapper.MesApsBatchAllocationMapper;
import com.kitex.mom.mes.mapper.MesApsSourceQuantityEventMapper;
import com.kitex.mom.mes.mapper.MesTaskMapper;
import com.kitex.mom.mes.service.MesApsSourceQuantityService;
import com.kitex.mom.oms.dto.OmsOrderLifeCycleDTO;
import com.kitex.mom.plan.feign.RemotePlnIssueService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/** 在原生产工单的冻结来源账上登记数量，并按逐计划永久请求回写 PLAN。 */
@Service
@RequiredArgsConstructor
public class MesApsSourceQuantityServiceImpl implements MesApsSourceQuantityService {

    private final MesTaskMapper taskMapper;
    private final MesApsBatchAllocationMapper allocationMapper;
    private final MesApsSourceQuantityEventMapper eventMapper;
    private final RemotePlnIssueService remotePlnIssueService;
    private final MesSourceQuantityPlanOutbox planOutbox;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void record(MesTaskEntity sourceTask, String requestId, MesSourceQuantityKind kind,
                       BigDecimal quantityDelta, String sourceReference, String content) {
        if (kind == MesSourceQuantityKind.REWORK_QUALIFIED || kind == MesSourceQuantityKind.REWORK_REJECTED) {
            throw new CheckedException("返工复检归集需要实际返工单与复检任务");
        }
        recordQuantities(sourceTask, requestId, kind, quantityDelta, sourceReference, content, false, null, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void recordReinspection(MesTaskEntity source, MesTaskEntity rework, MesSourceQuantityKind kind,
            BigDecimal delta, BigDecimal cumulative) {
        boolean released = kind == MesSourceQuantityKind.REWORK_QUALIFIED;
        if ((!released && kind != MesSourceQuantityKind.REWORK_REJECTED)
                || rework == null || source == null || !"REWORK".equals(rework.getResourceType())
                || !Objects.equals(source.getTenantId(), rework.getTenantId())
                || !Objects.equals(source.getFactoryCode(), rework.getFactoryCode())
                || !Objects.equals(source.getCode(), rework.getSourceTaskCode())
                || StrUtil.isBlank(rework.getReworkRequestId()) || rework.getReinspectionTaskId() == null
                || delta == null || delta.signum() <= 0 || cumulative == null || cumulative.compareTo(delta) < 0) {
            throw new CheckedException("返工复检数量必须属于原组织、原工单和已登记复检单");
        }
        if (Objects.requireNonNullElse(rework.getCompletionVersion(), 0) > 0
                && StrUtil.isBlank(source.getApsBatchNo())) {
            // 直连来源不会进入合批分摊分支，但也须等本轮一件的 PLAN 正向回执。
            receivedCompletionPlanRequest(rework);
        }
        String prefix = released ? "REWORK-QUALIFIED:" : "REWORK-REJECTED:";
        String request = prefix + reinspectionRequestCase(rework) + ":" + cumulative.stripTrailingZeros().toPlainString();
        String action = released ? "放行" : "拒绝";
        String content = "返工工单【" + rework.getCode() + "】复检累计" + action + "【" + cumulative + "】";
        recordQuantities(source, request, kind, delta, rework.getReinspectionTaskId().toString(), content, false, rework, null);
    }

    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY, rollbackFor = Exception.class)
    public void recordDeferred(
            MesTaskEntity sourceTask,
            String requestId,
            MesSourceQuantityKind kind,
            BigDecimal quantityDelta,
            String sourceReference,
            String content) {
        if (kind != MesSourceQuantityKind.QUALITY_REJECTED && kind != MesSourceQuantityKind.REWORK_COMPLETED
                && kind != MesSourceQuantityKind.UNQUALIFIED_REPORT) {
            throw new CheckedException("正式来源待发仅处理质量判退、组合报工不良或返工完工事实");
        }
        recordQuantities(
                sourceTask, requestId, kind, quantityDelta, sourceReference, content, true, null, null);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void recordReworkCreation(MesTaskEntity source, MesTaskEntity rework) {
        MesQualityGateSourceEvidence.scope();
        if (source == null || rework == null || !"REWORK".equals(rework.getResourceType())
                || !Objects.equals(source.getTenantId(), rework.getTenantId())
                || !Objects.equals(source.getFactoryCode(), rework.getFactoryCode())
                || !Objects.equals(source.getCode(), rework.getSourceTaskCode())
                || StrUtil.isBlank(rework.getReworkRequestId()) || rework.getNoticeNum() == null
                || rework.getNoticeNum().signum() <= 0) {
            throw new CheckedException("返工创建数量须来自同厂原工单的有效返工请求");
        }
        PiecePlan piece = null;
        if ("PROCEDURE".equals(rework.getSourceInspectionType()) && eventMapper.pieceCreationInstalled()) {
            var origin = eventMapper.creationOrigin(source.getTenantId(), source.getFactoryCode(),
                    rework.getSourceInspectionTaskId(), rework.getSourceHandleRecordId(), source.getCode());
            if (origin != null) {
                if (BigDecimal.ONE.compareTo(rework.getNoticeNum()) != 0 || StrUtil.isBlank(origin.issueNo())) {
                    throw new CheckedException("逐件返工须为原计划的一整件");
                }
                piece = new PiecePlan(origin.allocationId(), origin.issueNo());
            }
        }
        String request = rework.getReworkRequestId();
        String content = "质量处置创建返工工单【" + rework.getCode() + "】，返工数量【" + rework.getNoticeNum()
                + "】，原工单【" + source.getCode() + "】";
        recordQuantities(source, "REWORK-CREATED:" + request, MesSourceQuantityKind.REWORK_CREATED,
                rework.getNoticeNum(), request, content, false, null, piece);
    }

    /** 本件只生成一笔原计划分录。请求号沿用对应报工累计判退一件的永久编号。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void rejectPiece(MesTaskEntity task, long reportId, Long allocationId, String issueNo) {
        if (reportId <= 0 || StrUtil.isBlank(issueNo)) {
            throw new CheckedException("缺少逐件判退的原报工或来源计划");
        }
        recordQuantities(task, "QUALITY-REJECTED:" + reportId + ":1", MesSourceQuantityKind.QUALITY_REJECTED,
                BigDecimal.ONE, Long.toString(reportId), "按原实物判退报工【" + reportId + "】一件",
                true, null, new PiecePlan(allocationId, issueNo));
    }

    /** 源于原质检样本冻结的逐件计划归属。 */
    private record PiecePlan(Long allocationId, String issueNo) {
    }

    private void recordQuantities(
            MesTaskEntity sourceTask,
            String requestId,
            MesSourceQuantityKind kind,
            BigDecimal quantityDelta,
            String sourceReference,
            String content,
            boolean deferred,
            MesTaskEntity rework,
            PiecePlan piece) {
        MesQualityGateSourceEvidence.scope();
        if (sourceTask != null
                && (!Objects.equals(
                                sourceTask.getTenantId(),
                                com.kitex.common.data.tenant.TenantContextHolder.getTenantId())
                        || !Objects.equals(
                                sourceTask.getFactoryCode(),
                                com.kitex.common.data.orgFilter.FactoryContextHolder
                                        .getFactoryCode())))
            throw new CheckedException("来源数量必须属于实际租户和工厂");
        if (sourceTask == null
                || sourceTask.getId() == null
                || StrUtil.isBlank(sourceTask.getCode())) {
            throw new CheckedException("执行偏差归集缺少原生产工单");
        }
        String request = StrUtil.trim(requestId);
        if (StrUtil.isBlank(request) || request.length() > 120) {
            throw new CheckedException("执行偏差归集请求号不能为空且不能超过120位");
        }
        if (kind == null || quantityDelta == null || quantityDelta.signum() == 0) {
            throw new CheckedException("执行偏差归集类型和非零数量不能为空");
        }
        boolean reworkDeferred = deferred && kind == MesSourceQuantityKind.REWORK_COMPLETED;
        if (reworkDeferred) {
            rework = requireCompletedRework(sourceTask, request, quantityDelta, sourceReference);
        }
        String fingerprint = fingerprint(sourceTask, kind, quantityDelta, sourceReference);
        eventMapper.lockRequest(request);
        List<MesApsSourceQuantityEventEntity> existing =
                eventMapper.selectList(
                        new LambdaQueryWrapper<MesApsSourceQuantityEventEntity>()
                                .eq(
                                        MesApsSourceQuantityEventEntity::getTenantId,
                                        sourceTask.getTenantId())
                                .eq(
                                        MesApsSourceQuantityEventEntity::getFactoryCode,
                                        sourceTask.getFactoryCode())
                                .eq(MesApsSourceQuantityEventEntity::getRequestId, request));
        if (!existing.isEmpty()) {
            if (existing.stream()
                    .anyMatch(item -> !Objects.equals(item.getRequestFingerprint(), fingerprint))) {
                throw new CheckedException("执行偏差归集请求号已使用且载荷不一致：" + request);
            }
            if (piece != null && (existing.size() != 1
                    || !Objects.equals(existing.get(0).getSourceIssueNo(), piece.issueNo())
                    || BigDecimal.ONE.compareTo(existing.get(0).getQuantityDelta()) != 0)) {
                throw new CheckedException("原件已有不同的数量分录，请核对来源计划");
            }
            if (reworkDeferred) {
                planOutbox.requireExistingRework(sourceTask, request, fingerprint);
            } else if (deferred) {
                planOutbox.requireExisting(sourceTask, request, fingerprint);
            }
            return;
        }

        if (reworkDeferred) {
            planOutbox.requireAbsentRework(sourceTask, request);
        }
        List<MesApsBatchAllocationEntity> allocations = lockAllocations(sourceTask);
        List<OmsOrderLifeCycleDTO> callbacks = new ArrayList<>();
        if (allocations.isEmpty()) {
            if (StrUtil.isNotBlank(sourceTask.getApsBatchNo())) {
                throw new CheckedException("APS批次缺少冻结来源账，无法归集数量：" + sourceTask.getApsBatchNo());
            }
            if (StrUtil.isBlank(sourceTask.getPlanNo())) {
                throw new CheckedException("执行偏差归集工单未关联来源计划：" + sourceTask.getCode());
            }
            if (piece != null && (piece.allocationId() != null || !piece.issueNo().equals(sourceTask.getPlanNo()))) {
                throw new CheckedException("单件依据与工单直接来源计划不一致");
            }
            BigDecimal currentTotal = legacyTotal(sourceTask.getId(), kind);
            BigDecimal afterTotal = currentTotal.add(quantityDelta);
            validateLegacyTotals(sourceTask, kind, afterTotal);
            persist(
                    event(
                            sourceTask,
                            request,
                            fingerprint,
                            kind,
                            null,
                            sourceTask.getPlanNo(),
                            quantityDelta,
                            afterTotal,
                            sourceReference,
                            content),
                    deferred);
            callbacks.add(
                    callback(
                            sourceTask,
                            request,
                            kind,
                            null,
                            sourceTask.getPlanNo(),
                            quantityDelta,
                            content));
        } else {
            BigDecimal allocatedTotal =
                    allocations.stream()
                            .map(MesApsBatchAllocationEntity::getAllocatedQuantity)
                            .filter(Objects::nonNull)
                            .reduce(BigDecimal.ZERO, BigDecimal::add);
            if (sourceTask.getNoticeNum() == null
                    || allocatedTotal.compareTo(sourceTask.getNoticeNum()) != 0) {
                throw new CheckedException("APS来源账与工单数量不守恒：" + sourceTask.getApsBatchNo());
            }
            BigDecimal currentTotal =
                    allocations.stream()
                            .map(item -> current(item, kind))
                            .reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal afterTotal = currentTotal.add(quantityDelta);
            validateTotals(allocations, kind, afterTotal, allocatedTotal);
            List<BigDecimal> increments = List.of();
            if (kind == MesSourceQuantityKind.QUALITY_REJECTED) {
                increments = rejectionShares(allocations, allocatedTotal, afterTotal, quantityDelta, piece);
            } else if (rework != null) {
                increments = reworkShares(sourceTask, rework, allocations, quantityDelta, reworkDeferred);
            } else if (kind == MesSourceQuantityKind.REWORK_CREATED) {
                increments = piece == null
                        ? MesReworkSourceQuantityAllocation.proportionalCreation(allocations, allocatedTotal, afterTotal, quantityDelta)
                        : pieceCreationShares(allocations, piece);
            }
            BigDecimal assigned = BigDecimal.ZERO;
            for (int index = 0; index < allocations.size(); index++) {
                MesApsBatchAllocationEntity allocation = allocations.get(index);
                BigDecimal before = current(allocation, kind);
                BigDecimal target;
                if (!increments.isEmpty()) {
                    target = before.add(increments.get(index));
                } else if (index == allocations.size() - 1) {
                    target = afterTotal.subtract(assigned);
                } else {
                    target = afterTotal.multiply(allocation.getAllocatedQuantity())
                            .divide(allocatedTotal, 8, RoundingMode.HALF_UP);
                }
                BigDecimal delta = target.subtract(before);
                if (target.signum() < 0) {
                    throw new CheckedException("来源计划执行偏差累计量不能为负：" + allocation.getIssueNo());
                }
                if (!increments.isEmpty() && delta.signum() == 0) {
                    // 本笔只更新实际取得份额的计划，其他计划保留原累计。
                    continue;
                }
                assign(allocation, kind, target);
                if (allocationMapper.updateById(allocation) != 1) {
                    throw new CheckedException("APS来源数量账已被并发更新，请重试");
                }
                assigned = assigned.add(target);
                if (delta.signum() != 0) {
                    persist(
                            event(
                                    sourceTask,
                                    request,
                                    fingerprint,
                                    kind,
                                    allocation.getIssueId(),
                                    allocation.getIssueNo(),
                                    delta,
                                    target,
                                    sourceReference,
                                    content),
                            deferred);
                    callbacks.add(
                            callback(
                                    sourceTask,
                                    request,
                                    kind,
                                    allocation.getIssueId(),
                                    allocation.getIssueNo(),
                                    delta,
                                    content));
                }
            }
        }
        if (reworkDeferred) {
            planOutbox.enqueueRework(sourceTask, request, fingerprint, callbacks);
        } else if (deferred) {
            planOutbox.enqueue(sourceTask, request, fingerprint, callbacks);
        } else if (!callbacks.isEmpty()) {
            R<Boolean> result = remotePlnIssueService.edit(callbacks);
            if (result == null || !result.isOk() || !Boolean.TRUE.equals(result.getData())) {
                throw new CheckedException("执行偏差归集回写PLAN失败：" + sourceTask.getCode());
            }
        }
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public void reverseUnqualifiedExact(
            MesTaskEntity task, MesTaskReportUnqualifiedEntity report, long applicationId) {
        MesQualityGateSourceEvidence.scope();
        if (task == null || task.getId() == null || task.getId() <= 0 || StrUtil.isBlank(task.getCode())
                || report == null || report.getId() == null || report.getId() <= 0 || applicationId <= 0
                || StrUtil.isBlank(report.getRequestId()) || report.getUnqualifiedNum() == null
                || report.getUnqualifiedNum().signum() <= 0
                || !Objects.equals(task.getTenantId(), TenantContextHolder.getTenantId())
                || !Objects.equals(task.getFactoryCode(), FactoryContextHolder.getFactoryCode())
                || !Objects.equals(task.getTenantId(), report.getTenantId())
                || !Objects.equals(task.getFactoryCode(), report.getFactoryCode())
                || !Objects.equals(task.getCode(), report.getTaskCode())
                || !Objects.equals(task.getMatCode(), report.getMatCode())) {
            throw new CheckedException("不良撤回须引用同一实际组织、工单、物料及原报工");
        }
        var kind = MesSourceQuantityKind.UNQUALIFIED_REPORT;
        String originalRequest = "UNQUALIFIED-REPORT:" + report.getRequestId();
        String reference = report.getId().toString();
        String request = "UNQUALIFIED-REVERSE:" + reference + ":" + applicationId;
        eventMapper.lockRequest(originalRequest);
        eventMapper.lockRequest(request);
        var originals = eventsForRequest(task, originalRequest);
        var existing = eventsForRequest(task, request);
        boolean aps = StrUtil.isNotBlank(task.getApsBatchNo());
        if (!aps && StrUtil.isBlank(task.getPlanNo())) {
            if (!originals.isEmpty() || !existing.isEmpty()) {
                throw new CheckedException("原工单的计划归属已变化，请核对已有不良来源分录");
            }
            return;
        }

        BigDecimal quantity = report.getUnqualifiedNum();
        String originalFingerprint = fingerprint(task, kind, quantity, reference);
        checkUnqualifiedShares(task, originals, originalFingerprint, reference, quantity, aps);
        List<OmsOrderLifeCycleDTO> originalCallbacks = originals.stream()
                .map(row -> callback(task, originalRequest, kind, row.getSourceIssueId(), row.getSourceIssueNo(),
                        row.getQuantityDelta(), row.getEventContent()))
                .toList();
        planOutbox.requireUnqualifiedOriginal(task, originalRequest, originalFingerprint, originalCallbacks);

        String reverseFingerprint = fingerprint(task, kind, quantity.negate(), reference);
        String content = "撤回原生产不良【" + reference + "】，审批申请【" + applicationId + "】";
        List<OmsOrderLifeCycleDTO> reverseCallbacks = originals.stream()
                .map(row -> callback(task, request, kind, row.getSourceIssueId(), row.getSourceIssueNo(),
                        row.getQuantityDelta().negate(), content))
                .toList();
        if (!existing.isEmpty()) {
            checkUnqualifiedShares(task, existing, reverseFingerprint, reference, quantity.negate(), aps);
            for (var original : originals) {
                boolean matched = existing.stream().anyMatch(row ->
                        Objects.equals(row.getSourceIssueId(), original.getSourceIssueId())
                                && Objects.equals(row.getSourceIssueNo(), original.getSourceIssueNo())
                                && row.getQuantityDelta().compareTo(original.getQuantityDelta().negate()) == 0);
                if (!matched || existing.size() != originals.size()) {
                    throw new CheckedException("原不良撤回已有不同计划份额，禁止改原账");
                }
            }
            planOutbox.requireUnqualifiedOriginal(task, request, reverseFingerprint, reverseCallbacks);
            return;
        }

        // 与普通不良和成品入库同序锁源行，只扣当次原件分录，不能按今日比例重新摊分。
        var allocations = lockAllocations(task);
        if (!aps) {
            BigDecimal after = legacyTotal(task.getId(), kind).subtract(quantity);
            validateLegacyTotals(task, kind, after);
            persist(event(task, request, reverseFingerprint, kind, null, originals.get(0).getSourceIssueNo(),
                    quantity.negate(), after, reference, content), true);
        } else {
            BigDecimal allocated = allocations.stream().map(MesApsBatchAllocationEntity::getAllocatedQuantity)
                    .filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
            if (allocations.isEmpty() || task.getNoticeNum() == null || allocated.compareTo(task.getNoticeNum()) != 0) {
                throw new CheckedException("APS原计划分配与原工单数量不守恒，不能撤回不良");
            }
            validateTotals(allocations, kind, sum(allocations, kind).subtract(quantity), allocated);
            for (var original : originals) {
                var matched = allocations.stream()
                        .filter(row -> Objects.equals(row.getIssueId(), original.getSourceIssueId())
                                && Objects.equals(row.getIssueNo(), original.getSourceIssueNo()))
                        .toList();
                if (matched.size() != 1) {
                    throw new CheckedException("原不良计划份额无法唯一匹配当前冻结来源行");
                }
                var row = matched.get(0);
                BigDecimal inverse = original.getQuantityDelta().negate();
                BigDecimal after = current(row, kind).add(inverse);
                if (after.signum() < 0) {
                    throw new CheckedException("来源计划剩余不良量不足以撤回其原份额");
                }
                assign(row, kind, after);
                if (allocationMapper.updateById(row) != 1) {
                    throw new CheckedException("APS来源数量账已被并发更新，请重试原撤回");
                }
                persist(event(task, request, reverseFingerprint, kind, row.getIssueId(), row.getIssueNo(),
                        inverse, after, reference, content), true);
            }
        }
        planOutbox.enqueue(task, request, reverseFingerprint, reverseCallbacks);
    }

    /** 查询同组织的完整原请求，后续逐行核对工单归属，避免把别的工单正文当成原件。 */
    private List<MesApsSourceQuantityEventEntity> eventsForRequest(MesTaskEntity task, String request) {
        return eventMapper.selectList(new LambdaQueryWrapper<MesApsSourceQuantityEventEntity>()
                .eq(MesApsSourceQuantityEventEntity::getTenantId, task.getTenantId())
                .eq(MesApsSourceQuantityEventEntity::getFactoryCode, task.getFactoryCode())
                .eq(MesApsSourceQuantityEventEntity::getRequestId, request)
                .orderByAsc(MesApsSourceQuantityEventEntity::getId).last("LIMIT 5001"));
    }

    /** 正向和逆向都是报工来源增量，分别校验每份符号、身份和整笔守恒。 */
    private void checkUnqualifiedShares(
            MesTaskEntity task, List<MesApsSourceQuantityEventEntity> rows,
            String fingerprint, String reference, BigDecimal expected, boolean aps) {
        if (rows.isEmpty() || rows.size() > 5000 || (!aps && rows.size() != 1)) {
            throw new CheckedException("原不良缺少完整、唯一的直接计划或 APS 来源分录");
        }
        var sourceKeys = new HashSet<Object>();
        BigDecimal actual = BigDecimal.ZERO;
        for (var row : rows) {
            if (!Objects.equals(row.getMesTaskId(), task.getId())
                    || !Objects.equals(row.getMesTaskCode(), task.getCode())
                    || !Objects.equals(row.getApsBatchNo(), task.getApsBatchNo())
                    || !MesSourceQuantityKind.UNQUALIFIED_REPORT.name().equals(row.getEventKind())
                    || !Objects.equals(row.getSourceReference(), reference)
                    || !Objects.equals(row.getRequestFingerprint(), fingerprint)
                    || StrUtil.isBlank(row.getSourceIssueNo())
                    || row.getQuantityDelta() == null || row.getQuantityDelta().signum() != expected.signum()
                    || (aps && (row.getSourceIssueId() == null || row.getSourceIssueId() <= 0))
                    || (!aps && (row.getSourceIssueId() != null
                            || !Objects.equals(row.getSourceIssueNo(), task.getPlanNo())))
                    || !sourceKeys.add(Objects.requireNonNullElse(row.getSourceIssueId(), row.getSourceIssueNo()))) {
                throw new CheckedException("原不良计划份额的组织、工单、原件或方向无法核对");
            }
            actual = actual.add(row.getQuantityDelta());
        }
        if (actual.compareTo(expected) != 0) {
            throw new CheckedException("原不良计划份额与本次整笔撤回数量不守恒");
        }
    }

    /** 来源数量、实收和撤回共享原批次锁与冻结行顺序，锁保留到业务事务结束。 */
    private List<MesApsBatchAllocationEntity> lockAllocations(MesTaskEntity sourceTask) {
        taskMapper.acquireApsBatchTransactionLock(
                "SOURCE_QUANTITY:"
                        + StrUtil.blankToDefault(sourceTask.getApsBatchNo(), sourceTask.getCode()));
        // 与成品入库按同一冻结顺序锁行，再读取累计值，防止并发写入覆盖其他数量栏。
        return StrUtil.isBlank(sourceTask.getApsBatchNo())
                        ? List.of()
                        : allocationMapper.selectList(
                                new LambdaQueryWrapper<MesApsBatchAllocationEntity>()
                                        .eq(
                                                MesApsBatchAllocationEntity::getTenantId,
                                                sourceTask.getTenantId())
                                        .eq(
                                                MesApsBatchAllocationEntity::getFactoryCode,
                                                sourceTask.getFactoryCode())
                                        .eq(
                                                MesApsBatchAllocationEntity::getMesTaskId,
                                                sourceTask.getId())
                                        .orderByAsc(MesApsBatchAllocationEntity::getAllocationSeq)
                                        .last("FOR UPDATE"));
    }

    /** 逐件返工只消耗本件所属的冻结行，后续完工和复检沿这张返工单的分录继续。 */
    private List<BigDecimal> pieceCreationShares(List<MesApsBatchAllocationEntity> allocations, PiecePlan piece) {
        var shares = new ArrayList<BigDecimal>(allocations.size());
        int matches = 0;
        for (var row : allocations) {
            boolean same = Objects.equals(row.getId(), piece.allocationId()) && piece.issueNo().equals(row.getIssueNo());
            shares.add(same ? BigDecimal.ONE : BigDecimal.ZERO);
            if (same) {
                matches++;
            }
        }
        if (matches != 1) {
            throw new CheckedException("返工实物与原合批工单的冻结来源不一致");
        }
        return shares;
    }

    /**
     * 已知实物时只记原计划。批量判退仍尽量达到原累计比例，但每行只可新增其剩余额度，
     * 避免下一笔普通处置为恢复比例而从已判退的实物计划倒扣数量。
     */
    private List<BigDecimal> rejectionShares(List<MesApsBatchAllocationEntity> rows, BigDecimal total,
            BigDecimal after, BigDecimal delta, PiecePlan piece) {
        List<BigDecimal> shares = new ArrayList<>();
        List<BigDecimal> capacities = new ArrayList<>();
        BigDecimal left = delta;
        int matched = 0;
        if (total.signum() <= 0 || delta.signum() <= 0) {
            throw new CheckedException("质量判退须为正增量，且原分配总量必须大于零");
        }
        for (var row : rows) {
            BigDecimal before = current(row, MesSourceQuantityKind.QUALITY_REJECTED);
            BigDecimal quantity = row.getAllocatedQuantity();
            if (quantity == null || before.signum() < 0 || quantity.compareTo(before) < 0) {
                throw new CheckedException("来源计划已判退量与分配量不符：" + row.getIssueNo());
            }
            BigDecimal capacity = quantity.subtract(before);
            capacities.add(capacity);
            BigDecimal share = BigDecimal.ZERO;
            if (piece == null) {
                share = after.multiply(quantity).divide(total, 8, RoundingMode.HALF_UP)
                        .subtract(before).max(BigDecimal.ZERO).min(capacity).min(left);
            } else if (Objects.equals(piece.allocationId(), row.getId()) && piece.issueNo().equals(row.getIssueNo())) {
                matched++;
                share = delta.min(capacity);
            }
            shares.add(share);
            left = left.subtract(share);
        }
        if (piece == null) {
            // 尾差优先归到冻结顺序最末的可用来源，保留原批级舍入规则。
            for (int i = rows.size() - 1; i >= 0 && left.signum() > 0; i--) {
                BigDecimal extra = capacities.get(i).subtract(shares.get(i)).min(left);
                shares.set(i, shares.get(i).add(extra));
                left = left.subtract(extra);
            }
        }
        if (left.signum() != 0 || (piece != null && matched != 1)) {
            throw new CheckedException("判退原计划未唯一匹配或该计划剩余额度不足");
        }
        return shares;
    }

    /**
     * 已有原请求分录时按返工单独立核账。同一原工单下其他返工可以先完工或先判定。
     * 早期只登记来源汇总且未保存本单创建分录的工单，完工沿用原有剩余额度算法。
     */
    private List<BigDecimal> reworkShares(MesTaskEntity source, MesTaskEntity rework,
            List<MesApsBatchAllocationEntity> allocations, BigDecimal quantity, boolean completing) {
        String caseId = rework.getReworkRequestId();
        MesSourceQuantityKind originKind = completing ? MesSourceQuantityKind.REWORK_CREATED
                : MesSourceQuantityKind.REWORK_COMPLETED;
        String originRequest = completing ? "REWORK-CREATED:" + caseId : receivedCompletionPlanRequest(rework);
        var origin = eventMapper.selectList(sourceEvents(source)
                .eq(MesApsSourceQuantityEventEntity::getRequestId, originRequest)
                .eq(MesApsSourceQuantityEventEntity::getEventKind, originKind.name()));
        if (completing && origin.isEmpty()) {
            // 旧部署可能只有汇总额度。存在其他未记完工的返工单时，余额不能证明属于哪张原单。
            if (eventMapper.hasUnsettledSibling(source.getTenantId(), source.getFactoryCode(),
                    source.getId(), source.getCode(), rework.getId())) {
                throw new CheckedException("返工单缺少原创建分录且同工单另有未核清返工，请核对来源：" + caseId);
            }
            return MesReworkSourceQuantityAllocation.increments(allocations, quantity);
        }
        List<MesApsSourceQuantityEventEntity> decisions = List.of();
        if (!completing) {
            // 工序检和成品检分别编号。先按复检任务缩小范围，再精确匹配本返工的请求段。
            decisions = eventMapper.selectList(sourceEvents(source)
                    .eq(MesApsSourceQuantityEventEntity::getSourceReference, rework.getReinspectionTaskId().toString())
                    .in(MesApsSourceQuantityEventEntity::getEventKind,
                            MesSourceQuantityKind.REWORK_QUALIFIED.name(), MesSourceQuantityKind.REWORK_REJECTED.name()))
                    .stream().filter(row -> belongsToReinspection(row, reinspectionRequestCase(rework))).toList();
        }
        return MesReworkSourceQuantityAllocation.fromOriginal(allocations, origin, decisions, quantity,
                completing ? rework.getNoticeNum() : rework.getCompleteNum(),
                completing ? caseId : rework.getCode(),
                MaterialInboundAllocationMode.WHOLE_IN_ORDER.name().equals(source.getInboundAllocationMode()), completing);
    }

    /** 旧复检沿用原永久编号，新完成一轮的数量回传按工单世代隔离。 */
    private String reinspectionRequestCase(MesTaskEntity rework) {
        int version = Objects.requireNonNullElse(rework.getCompletionVersion(), 0);
        return version > 0 ? "PIECE-RW-INSPECTION:" + rework.getId() + ":V" + version : rework.getReworkRequestId();
    }

    private String receivedCompletionPlanRequest(MesTaskEntity rework) {
        int version = Objects.requireNonNullElse(rework.getCompletionVersion(), 0);
        if (version == 0) {
            return "REWORK-COMPLETED:" + rework.getReworkRequestId();
        }
        String request = eventMapper.receivedSuccessorPlanRequest(rework.getTenantId(), rework.getFactoryCode(),
                rework.getId(), version);
        if (StrUtil.isBlank(request)) {
            throw new CheckedException("本轮重报的计划完工尚未签收，复检结果须按原号重试");
        }
        return request;
    }

    private LambdaQueryWrapper<MesApsSourceQuantityEventEntity> sourceEvents(MesTaskEntity source) {
        return new LambdaQueryWrapper<MesApsSourceQuantityEventEntity>()
                .eq(MesApsSourceQuantityEventEntity::getTenantId, source.getTenantId())
                .eq(MesApsSourceQuantityEventEntity::getFactoryCode, source.getFactoryCode())
                .eq(MesApsSourceQuantityEventEntity::getMesTaskId, source.getId());
    }

    /** 永久请求的末段是同类型累计量，原返工请求号本身允许包含冒号。 */
    private boolean belongsToReinspection(MesApsSourceQuantityEventEntity row, String caseId) {
        String prefix = MesSourceQuantityKind.REWORK_QUALIFIED.name().equals(row.getEventKind())
                ? "REWORK-QUALIFIED:" : "REWORK-REJECTED:";
        String request = row.getRequestId();
        int last = request == null ? -1 : request.lastIndexOf(':');
        return last > 0 && request.substring(0, last).equals(prefix + caseId);
    }

    private MesTaskEntity requireCompletedRework(
            MesTaskEntity source, String request, BigDecimal delta, String reference) {
        var actual =
                taskMapper.selectOne(
                        new LambdaQueryWrapper<MesTaskEntity>()
                                .eq(MesTaskEntity::getId, source.getId())
                                .eq(MesTaskEntity::getTenantId, source.getTenantId())
                                .eq(MesTaskEntity::getFactoryCode, source.getFactoryCode()));
        var rework =
                taskMapper.selectOne(
                        new LambdaQueryWrapper<MesTaskEntity>()
                                .eq(MesTaskEntity::getCode, StrUtil.trim(reference))
                                .eq(MesTaskEntity::getTenantId, source.getTenantId())
                                .eq(MesTaskEntity::getFactoryCode, source.getFactoryCode())
                                .last("FOR UPDATE"));
        if (actual == null
                || rework == null
                || !"REWORK".equals(rework.getResourceType())
                || !"FINISH".equals(rework.getStatus())
                || Objects.equals(actual.getId(), rework.getId())
                || !Objects.equals(actual.getCode(), source.getCode())
                || !Objects.equals(actual.getMatCode(), source.getMatCode())
                || !Objects.equals(actual.getPlanNo(), source.getPlanNo())
                || !Objects.equals(actual.getApsBatchNo(), source.getApsBatchNo())
                || actual.getNoticeNum() == null
                || source.getNoticeNum() == null
                || actual.getNoticeNum().compareTo(source.getNoticeNum()) != 0
                || !Objects.equals(rework.getSourceTaskCode(), source.getCode())
                || StrUtil.isBlank(rework.getReworkRequestId())
                || !request.equals("REWORK-COMPLETED:" + rework.getReworkRequestId())
                || delta == null
                || delta.signum() <= 0
                || rework.getCompleteNum() == null
                || rework.getCompleteNum().compareTo(delta) != 0) {
            throw new CheckedException("返工来源通知必须对应实际原工单、已完工返工单和准确累计量");
        }
        return rework;
    }

    private void persist(MesApsSourceQuantityEventEntity event, boolean deferred) {
        if (eventMapper.insert(event) != 1) throw new CheckedException("来源数量事实未保存，已整体回滚");
    }

    private void validateTotals(List<MesApsBatchAllocationEntity> allocations, MesSourceQuantityKind kind,
                                BigDecimal afterTotal, BigDecimal allocatedTotal) {
        if (afterTotal.signum() < 0) throw new CheckedException("执行偏差累计量不能为负");
        if (kind == MesSourceQuantityKind.UNQUALIFIED_REPORT || kind == MesSourceQuantityKind.QUALITY_ISOLATED
                || kind == MesSourceQuantityKind.QUALITY_RELEASED
                || kind == MesSourceQuantityKind.QUALITY_REJECTED || kind == MesSourceQuantityKind.SCRAP) {
            if (afterTotal.compareTo(allocatedTotal) > 0) {
                throw new CheckedException("执行偏差累计量超过APS批次分配量：" + kind);
            }
        }
        BigDecimal unqualified = kind == MesSourceQuantityKind.UNQUALIFIED_REPORT ? afterTotal
                : sum(allocations, MesSourceQuantityKind.UNQUALIFIED_REPORT);
        BigDecimal isolated = kind == MesSourceQuantityKind.QUALITY_ISOLATED ? afterTotal
                : sum(allocations, MesSourceQuantityKind.QUALITY_ISOLATED);
        BigDecimal released = kind == MesSourceQuantityKind.QUALITY_RELEASED ? afterTotal
                : sum(allocations, MesSourceQuantityKind.QUALITY_RELEASED);
        if (released.compareTo(unqualified.max(isolated)) > 0) {
            throw new CheckedException("QMS放行累计量超过已上报不合格或已隔离数量");
        }
        BigDecimal rework = sum(allocations, MesSourceQuantityKind.REWORK_CREATED);
        BigDecimal completed = kind == MesSourceQuantityKind.REWORK_COMPLETED ? afterTotal
                : sum(allocations, MesSourceQuantityKind.REWORK_COMPLETED);
        BigDecimal qualified = kind == MesSourceQuantityKind.REWORK_QUALIFIED ? afterTotal
                : sum(allocations, MesSourceQuantityKind.REWORK_QUALIFIED);
        BigDecimal rejected = kind == MesSourceQuantityKind.REWORK_REJECTED ? afterTotal
                : sum(allocations, MesSourceQuantityKind.REWORK_REJECTED);
        if (kind == MesSourceQuantityKind.REWORK_CREATED) rework = afterTotal;
        if (completed.compareTo(rework) > 0 || qualified.add(rejected).compareTo(completed) > 0) {
            throw new CheckedException("返工创建、完工与复检处置数量不守恒");
        }
    }

    private void validateLegacyTotals(MesTaskEntity task, MesSourceQuantityKind kind, BigDecimal afterTotal) {
        if (afterTotal.signum() < 0) throw new CheckedException("执行偏差累计量不能为负");
        if ((kind == MesSourceQuantityKind.UNQUALIFIED_REPORT || kind == MesSourceQuantityKind.QUALITY_ISOLATED
                || kind == MesSourceQuantityKind.QUALITY_RELEASED
                || kind == MesSourceQuantityKind.QUALITY_REJECTED || kind == MesSourceQuantityKind.SCRAP)
                && (task.getNoticeNum() == null || afterTotal.compareTo(task.getNoticeNum()) > 0)) {
            throw new CheckedException("执行偏差累计量超过工单数量：" + kind);
        }
        BigDecimal unqualified = kind == MesSourceQuantityKind.UNQUALIFIED_REPORT ? afterTotal
                : legacyTotal(task.getId(), MesSourceQuantityKind.UNQUALIFIED_REPORT);
        BigDecimal isolated = kind == MesSourceQuantityKind.QUALITY_ISOLATED ? afterTotal
                : legacyTotal(task.getId(), MesSourceQuantityKind.QUALITY_ISOLATED);
        BigDecimal released = kind == MesSourceQuantityKind.QUALITY_RELEASED ? afterTotal
                : legacyTotal(task.getId(), MesSourceQuantityKind.QUALITY_RELEASED);
        if (released.compareTo(unqualified.max(isolated)) > 0) {
            throw new CheckedException("QMS放行累计量超过已上报不合格或已隔离数量");
        }
        BigDecimal created = kind == MesSourceQuantityKind.REWORK_CREATED ? afterTotal
                : legacyTotal(task.getId(), MesSourceQuantityKind.REWORK_CREATED);
        BigDecimal completed = kind == MesSourceQuantityKind.REWORK_COMPLETED ? afterTotal
                : legacyTotal(task.getId(), MesSourceQuantityKind.REWORK_COMPLETED);
        BigDecimal qualified = kind == MesSourceQuantityKind.REWORK_QUALIFIED ? afterTotal
                : legacyTotal(task.getId(), MesSourceQuantityKind.REWORK_QUALIFIED);
        BigDecimal rejected = kind == MesSourceQuantityKind.REWORK_REJECTED ? afterTotal
                : legacyTotal(task.getId(), MesSourceQuantityKind.REWORK_REJECTED);
        if (completed.compareTo(created) > 0 || qualified.add(rejected).compareTo(completed) > 0) {
            throw new CheckedException("返工创建、完工与复检处置数量不守恒");
        }
    }

    /** 直连计划保留原完工分录，净额冲回独立取得。APS 从同锁下已冲回的冻结来源行读累计。 */
    private BigDecimal legacyTotal(Long taskId, MesSourceQuantityKind kind) {
        Long tenant = TenantContextHolder.getTenantId();
        String factory = FactoryContextHolder.getFactoryCode();
        BigDecimal total = eventMapper
                .selectList(
                        new LambdaQueryWrapper<MesApsSourceQuantityEventEntity>()
                                .eq(MesApsSourceQuantityEventEntity::getMesTaskId, taskId)
                                .eq(MesApsSourceQuantityEventEntity::getTenantId, tenant)
                                .eq(MesApsSourceQuantityEventEntity::getFactoryCode, factory)
                                .eq(MesApsSourceQuantityEventEntity::getEventKind, kind.name()))
                .stream()
                .map(MesApsSourceQuantityEventEntity::getQuantityDelta)
                .filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (kind == MesSourceQuantityKind.REWORK_COMPLETED && eventMapper.piecePlanInverseInstalled()) {
            BigDecimal reversed = eventMapper.directPiecePlanInverseTotal(tenant, factory, taskId);
            if (reversed == null || reversed.signum() < 0 || reversed.compareTo(total) > 0) {
                throw new CheckedException("直连计划返工完工累计与实际冲减原件不一致");
            }
            return total.subtract(reversed);
        }
        return total;
    }

    private BigDecimal sum(List<MesApsBatchAllocationEntity> allocations, MesSourceQuantityKind kind) {
        return allocations.stream().map(item -> current(item, kind)).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private BigDecimal current(MesApsBatchAllocationEntity item, MesSourceQuantityKind kind) {
        BigDecimal value = switch (kind) {
            case UNQUALIFIED_REPORT -> item.getUnqualifiedQuantity();
            case QUALITY_ISOLATED -> item.getQualityIsolatedQuantity();
            case QUALITY_RELEASED -> item.getQualityReleasedQuantity();
            case QUALITY_REJECTED -> item.getQualityRejectedQuantity();
            case SCRAP -> item.getScrapQuantity();
            case REWORK_CREATED -> item.getReworkQuantity();
            case REWORK_COMPLETED -> item.getReworkCompletedQuantity();
            case REWORK_QUALIFIED -> item.getReworkQualifiedQuantity();
            case REWORK_REJECTED -> item.getReworkRejectedQuantity();
        };
        return Objects.requireNonNullElse(value, BigDecimal.ZERO);
    }

    private void assign(MesApsBatchAllocationEntity item, MesSourceQuantityKind kind, BigDecimal value) {
        switch (kind) {
            case UNQUALIFIED_REPORT -> item.setUnqualifiedQuantity(value);
            case QUALITY_ISOLATED -> item.setQualityIsolatedQuantity(value);
            case QUALITY_RELEASED -> item.setQualityReleasedQuantity(value);
            case QUALITY_REJECTED -> item.setQualityRejectedQuantity(value);
            case SCRAP -> item.setScrapQuantity(value);
            case REWORK_CREATED -> item.setReworkQuantity(value);
            case REWORK_COMPLETED -> item.setReworkCompletedQuantity(value);
            case REWORK_QUALIFIED -> item.setReworkQualifiedQuantity(value);
            case REWORK_REJECTED -> item.setReworkRejectedQuantity(value);
        }
    }

    private MesApsSourceQuantityEventEntity event(
            MesTaskEntity task,
            String requestId,
            String fingerprint,
            MesSourceQuantityKind kind,
            Long issueId,
            String issueNo,
            BigDecimal delta,
            BigDecimal after,
            String reference,
            String content) {
        var row =
                new MesApsSourceQuantityEventEntity()
                        .setRequestId(requestId)
                        .setRequestFingerprint(fingerprint)
                        .setEventKind(kind.name())
                        .setMesTaskId(task.getId())
                        .setMesTaskCode(task.getCode())
                        .setApsBatchNo(task.getApsBatchNo())
                        .setSourceIssueId(issueId)
                        .setSourceIssueNo(issueNo)
                        .setQuantityDelta(delta)
                        .setQuantityAfter(after)
                        .setSourceReference(StrUtil.trim(reference))
                        .setEventContent(StrUtil.maxLength(StrUtil.trim(content), 1000))
                        .setOccurredTime(LocalDateTime.now())
                        .setFactoryCode(task.getFactoryCode());
        row.setTenantId(task.getTenantId());
        return row;
    }

    private OmsOrderLifeCycleDTO callback(MesTaskEntity task, String requestId, MesSourceQuantityKind kind,
                                          Long issueId, String issueNo, BigDecimal delta, String content) {
        OmsOrderLifeCycleDTO dto = new OmsOrderLifeCycleDTO();
        dto.setRequestId(callbackRequestId(requestId, Objects.requireNonNullElse(issueId, issueNo)));
        dto.setNo(issueNo);
        dto.setProductCode(task.getMatCode());
        dto.setType("mes");
        dto.setContent(content);
        switch (kind) {
            case UNQUALIFIED_REPORT -> dto.setUnqualifiedNum(delta);
            case QUALITY_ISOLATED -> dto.setQualityIsolatedNum(delta);
            case QUALITY_RELEASED -> dto.setQualityReleasedNum(delta);
            case QUALITY_REJECTED -> dto.setQualityRejectedNum(delta);
            case SCRAP -> dto.setScrapNum(delta);
            case REWORK_CREATED -> dto.setReworkNum(delta);
            case REWORK_COMPLETED -> dto.setReworkCompletedNum(delta);
            case REWORK_QUALIFIED -> dto.setReworkQualifiedNum(delta);
            case REWORK_REJECTED -> dto.setReworkRejectedNum(delta);
        }
        return dto;
    }

    private String callbackRequestId(String requestId, Object sourceIssue) {
        String prefix = "MES-SOURCE-QTY:" + requestId + ":";
        String raw = prefix + sourceIssue;
        if (raw.length() <= 200) {
            return raw;
        }
        // 长来源号保留撤回原报工及审批标识，供 PLAN 定位、核对负向回执。
        return (requestId.startsWith("UNQUALIFIED-REVERSE:") ? prefix : "MES-SOURCE-QTY:")
                + "SHA256:" + sha256(raw);
    }

    private String fingerprint(MesTaskEntity task, MesSourceQuantityKind kind, BigDecimal delta, String reference) {
        try {
            String raw = String.join("|", String.valueOf(task.getId()), task.getCode(), kind.name(),
                    delta.stripTrailingZeros().toPlainString(), StrUtil.nullToEmpty(reference).trim());
            return sha256(raw);
        } catch (Exception exception) {
            throw new CheckedException("执行偏差归集指纹生成失败");
        }
    }

    private String sha256(String raw) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new CheckedException("执行偏差归集摘要生成失败");
        }
    }
}
