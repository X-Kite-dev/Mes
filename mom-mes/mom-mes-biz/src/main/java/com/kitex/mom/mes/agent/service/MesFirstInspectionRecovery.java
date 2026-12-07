package com.kitex.mom.mes.agent.service;

import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.mom.mes.agent.dto.MesFirstInspectionReview.Change;
import com.kitex.mom.mes.agent.dto.MesFirstInspectionReview.ReleaseState;
import com.kitex.mom.mes.agent.dto.MesFirstInspectionReview.RunState;
import com.kitex.mom.mes.entity.MesChangePointHandleEntity;
import com.kitex.mom.mes.entity.MesChangePointOperationEntity;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskExecutionSegmentEntity;
import com.kitex.mom.mes.mapper.MesChangePointOperationMapper;
import com.kitex.mom.mes.mapper.MesTaskExecutionSegmentMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Set;

/** 在原首检的读取事务内核对变化点审批及其后同一派工的实际复产。 */
@Component
@RequiredArgsConstructor
public class MesFirstInspectionRecovery {

    private static final Set<String> PAUSE_REASONS = Set.of(
            "PAUSE", "MANUAL_PAUSE", "MOBILE_MANUAL_PAUSE", "CHANGE_POINT_PAUSE", "ANDON_PAUSE");
    private static final Set<String> ENDED = Set.of("FINISH", "CLOSE");
    private final MesChangePointOperationMapper operations;
    private final MesTaskExecutionSegmentMapper segments;

    /**
     * 读取已经核对组织、首检和变化点归属的原单。审批按当前处置阶段认定。
     * 复产时间取本轮暂停、批准之后的首个原派工生产段，跨派工及证据不全时保留待核。
     */
    public Change read(MesTaskArrangeEntity dispatch, MesChangePointHandleEntity event, String assignedNames) {
        ReleaseState release = releaseState(event);
        RunEvidence run = release == ReleaseState.APPROVED
                ? actualRun(dispatch, event) : new RunEvidence(RunState.UNVERIFIED, null, null);
        var segment = run.segment();
        boolean hasDecision = release == ReleaseState.APPROVED || release == ReleaseState.REJECTED;
        return new Change(event.getEventCode(), event.getStatus(), event.getProductionReleaseRequired(), assignedNames,
                hasDecision ? event.getReleaseDecision() : null, hasDecision ? event.getReleaseTime() : null,
                segment == null ? null : segment.getStartTime(), release, hasDecision ? event.getReleaseApproverName() : null,
                release == ReleaseState.PENDING ? event.getReleaseDeadline() : null,
                run.state(), run.pausedAt(), segment == null ? null : segment.getId().toString());
    }

    private ReleaseState releaseState(MesChangePointHandleEntity event) {
        String status = Objects.toString(event.getStatus(), "");
        if ("9".equals(status)) {
            return ReleaseState.CANCELLED;
        }
        if (Boolean.FALSE.equals(event.getProductionReleaseRequired())) {
            return ReleaseState.NOT_REQUIRED;
        }
        if (!Boolean.TRUE.equals(event.getProductionReleaseRequired())) {
            return ReleaseState.UNVERIFIED;
        }
        if ("R".equals(status)) {
            return ReleaseState.PENDING;
        }
        String decision = event.getReleaseDecision();
        if (Set.of("M", "1").contains(status)) {
            return "APPROVE".equals(decision) && event.getReleaseTime() != null
                    ? ReleaseState.APPROVED : ReleaseState.UNVERIFIED;
        }
        if (Set.of("0", "A", "V").contains(status)) {
            if ("APPROVE".equals(decision)) {
                return ReleaseState.REOPENED;
            }
            return "REJECT".equals(decision) ? ReleaseState.REJECTED : ReleaseState.IN_PROGRESS;
        }
        return ReleaseState.UNVERIFIED;
    }

    private RunEvidence actualRun(MesTaskArrangeEntity dispatch, MesChangePointHandleEntity event) {
        if (!dispatch.getCode().equals(event.getArrangeCode())) {
            return new RunEvidence(RunState.OUT_OF_SCOPE, null, null);
        }
        LocalDateTime release = event.getReleaseTime();
        LocalDateTime trigger = event.getTriggerTime();
        if (trigger == null || release.isBefore(trigger)) {
            return new RunEvidence(RunState.UNVERIFIED, null, null);
        }
        String approvedDispatchStatus = dispatchStatusAtApproval(dispatch, event);
        if ("PRODUCT".equals(approvedDispatchStatus)) {
            return new RunEvidence(RunState.NO_RESTART_REQUIRED, null, null);
        }
        // 批准前尚未开工时，首段必须与派工留存的首次开工时刻一致。
        boolean firstStart = "RECEIVE".equals(approvedDispatchStatus);
        LocalDateTime pause = null;
        LocalDateTime earliest = trigger;
        if (!firstStart) {
            LocalDateTime reopened = lastMonitoringFailure(event, trigger, release);
            LocalDateTime cycleStart = reopened == null ? trigger : reopened;
            pause = confirmedPause(dispatch, event, cycleStart, "PAUSE".equals(approvedDispatchStatus));
            if (pause == null) {
                return new RunEvidence(RunState.MISSING_PAUSE, null, null);
            }
            earliest = pause;
        }
        return firstProduction(dispatch, release, earliest, pause, firstStart);
    }

    /** 通过审批的冻结快照用于区分首次开工、暂停后复工和批准时持续生产。 */
    private String dispatchStatusAtApproval(MesTaskArrangeEntity dispatch, MesChangePointHandleEntity event) {
        String snapshot = event.getReleaseEvidenceSnapshot();
        if (snapshot == null || !evidenceFingerprint(snapshot).equals(event.getReleaseEvidenceFingerprint())) {
            return null;
        }
        try {
            var evidence = JSONUtil.parseObj(snapshot);
            boolean exactSource = "MES_CHANGE_POINT_RELEASE_V3".equals(evidence.getStr("version"))
                    && dispatch.getId().toString().equals(evidence.getStr("arrangeId"))
                    && event.getId().toString().equals(evidence.getStr("eventId"))
                    && event.getEventCode().equals(evidence.getStr("eventCode"))
                    && dispatch.getTenantId().toString().equals(evidence.getStr("tenantId"))
                    && dispatch.getFactoryCode().equals(evidence.getStr("factoryCode"))
                    && dispatch.getCode().equals(evidence.getStr("arrangeCode"))
                    && dispatch.getTaskCode().equals(evidence.getStr("taskCode"))
                    && dispatch.getProduceTaskCode().equals(evidence.getStr("produceTaskCode"));
            return exactSource ? evidence.getStr("arrangeStatus") : null;
        } catch (RuntimeException invalid) {
            return null; // 旧审批正文不可读取时保留暂停和生产段的核对结果。
        }
    }

    /** 与审批写入使用同一 UTF-8 原文及摘要格式，避免按解析后的 JSON 重排字段。 */
    private static String evidenceFingerprint(String snapshot) {
        try {
            var bytes = MessageDigest.getInstance("SHA-256").digest(snapshot.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("无法核对复产审批凭据指纹", failure);
        }
    }

    private RunEvidence firstProduction(MesTaskArrangeEntity dispatch, LocalDateTime approvedAt,
            LocalDateTime earliest, LocalDateTime pause, boolean firstStart) {
        // 保留本轮暂停或触发后的首个时段。若它早于批准或有历史缺口，不能拿更晚的时段掩盖。
        var first = segments.selectOne(productionSegments(dispatch)
                .ge(MesTaskExecutionSegmentEntity::getStartTime, earliest)
                .orderByAsc(MesTaskExecutionSegmentEntity::getStartTime, MesTaskExecutionSegmentEntity::getId)
                .last("LIMIT 1"));
        if (first == null) {
            String status = Objects.toString(dispatch.getStatus(), "");
            RunState state = RunState.UNVERIFIED;
            if (firstStart ? "RECEIVE".equals(status) && dispatch.getStartTime() == null : "PAUSE".equals(status)) {
                state = RunState.AWAITING_START;
            } else if (ENDED.contains(status)) {
                state = RunState.DISPATCH_ENDED;
            }
            return new RunEvidence(state, pause, null);
        }
        if (first.getId() == null || first.getId() <= 0 || !validRun(first)
                || (firstStart && (!Integer.valueOf(1).equals(first.getSegmentNo())
                        || !first.getStartTime().equals(dispatch.getStartTime())))) {
            return new RunEvidence(RunState.UNVERIFIED, pause, null);
        }
        if (!first.getStartTime().isAfter(approvedAt)) {
            return new RunEvidence(RunState.TIMELINE_CONFLICT, pause, null);
        }
        return new RunEvidence(RunState.STARTED, pause, first);
    }

    private LocalDateTime lastMonitoringFailure(MesChangePointHandleEntity event, LocalDateTime trigger,
            LocalDateTime release) {
        var failure = operations.selectOne(new LambdaQueryWrapper<MesChangePointOperationEntity>()
                .select(MesChangePointOperationEntity::getOperationTime)
                .eq(MesChangePointOperationEntity::getTenantId, event.getTenantId())
                .eq(MesChangePointOperationEntity::getFactoryCode, event.getFactoryCode())
                .eq(MesChangePointOperationEntity::getHandleId, event.getId())
                .eq(MesChangePointOperationEntity::getEventCode, event.getEventCode())
                .eq(MesChangePointOperationEntity::getOperationType, "MONITOR_FAIL")
                .eq(MesChangePointOperationEntity::getBeforeStatus, "M")
                .eq(MesChangePointOperationEntity::getAfterStatus, "A")
                .ge(MesChangePointOperationEntity::getOperationTime, trigger)
                .le(MesChangePointOperationEntity::getOperationTime, release)
                .orderByDesc(MesChangePointOperationEntity::getOperationTime, MesChangePointOperationEntity::getId)
                .last("LIMIT 1"));
        return failure == null ? null : failure.getOperationTime();
    }

    /**
     * 原联动暂停可以直接回核。加严巡检复开之后，上一轮的暂停不能覆盖本轮。
     * 现场手动暂停使用 MES 原生产段的关闭时刻，排除历史补段及非暂停关闭。
     */
    private LocalDateTime confirmedPause(MesTaskArrangeEntity dispatch, MesChangePointHandleEntity event,
            LocalDateTime cycleStart, boolean pausedAtApproval) {
        LocalDateTime release = event.getReleaseTime();
        LocalDateTime recorded = event.getProductionPauseTime();
        boolean confirmed = Boolean.TRUE.equals(event.getProductionPaused()) && recorded != null
                && !recorded.isBefore(event.getTriggerTime()) && !recorded.isAfter(release);
        if (confirmed && recorded.isBefore(cycleStart)) {
            // 加严结果可能在第一次复工前就返回。只有冻结事实仍为暂停且期间无开工段，才沿用这一次暂停。
            confirmed = pausedAtApproval && !segments.exists(productionSegments(dispatch)
                    .ge(MesTaskExecutionSegmentEntity::getStartTime, recorded)
                    .lt(MesTaskExecutionSegmentEntity::getStartTime, cycleStart));
        }

        var stopped = segments.selectOne(productionSegments(dispatch)
                .eq(MesTaskExecutionSegmentEntity::getStatus, "CLOSED")
                .in(MesTaskExecutionSegmentEntity::getCloseReason, PAUSE_REASONS)
                .apply("end_time > start_time")
                .ge(MesTaskExecutionSegmentEntity::getEndTime, cycleStart)
                .le(MesTaskExecutionSegmentEntity::getEndTime, release)
                .orderByAsc(MesTaskExecutionSegmentEntity::getEndTime, MesTaskExecutionSegmentEntity::getId)
                .last("LIMIT 1"));
        if (stopped == null) {
            return confirmed ? recorded : null;
        }
        // 同一轮有多次停机时，从最早可核对的暂停起查，避免用最后一次暂停掩盖审批前的生产段。
        LocalDateTime stoppedAt = stopped.getEndTime();
        return confirmed && recorded.isBefore(stoppedAt) ? recorded : stoppedAt;
    }

    private LambdaQueryWrapper<MesTaskExecutionSegmentEntity> productionSegments(MesTaskArrangeEntity dispatch) {
        return new LambdaQueryWrapper<MesTaskExecutionSegmentEntity>()
                .eq(MesTaskExecutionSegmentEntity::getTenantId, dispatch.getTenantId())
                .eq(MesTaskExecutionSegmentEntity::getFactoryCode, dispatch.getFactoryCode())
                .eq(MesTaskExecutionSegmentEntity::getArrangeId, dispatch.getId())
                .eq(MesTaskExecutionSegmentEntity::getArrangeCode, dispatch.getCode())
                .eq(MesTaskExecutionSegmentEntity::getTaskCode, dispatch.getTaskCode())
                .eq(MesTaskExecutionSegmentEntity::getProduceTaskCode, dispatch.getProduceTaskCode())
                .eq(MesTaskExecutionSegmentEntity::getSegmentType, "RUN");
    }

    private boolean validRun(MesTaskExecutionSegmentEntity segment) {
        if ("OPEN".equals(segment.getStatus())) {
            return segment.getEndTime() == null && segment.getCloseReason() == null;
        }
        return "CLOSED".equals(segment.getStatus()) && segment.getEndTime() != null
                && segment.getEndTime().isAfter(segment.getStartTime()) && !"LEGACY_GAP".equals(segment.getCloseReason());
    }

    private record RunEvidence(RunState state, LocalDateTime pausedAt, MesTaskExecutionSegmentEntity segment) {
    }
}
