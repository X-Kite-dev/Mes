package com.kitex.mom.mes.agent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.component.PermissionService;
import com.kitex.mom.mes.agent.dto.MesFirstInspectionReview;
import com.kitex.mom.mes.entity.MesChangePointHandleEntity;
import com.kitex.mom.mes.entity.MesInspectionGenRecordEntity;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.mapper.MesChangePointHandleMapper;
import com.kitex.mom.mes.mapper.MesInspectionGenRecordMapper;
import com.kitex.mom.mes.mapper.MesTaskArrangeMapper;
import com.kitex.mom.mes.service.impl.MesActualFactoryAccessService;
import com.kitex.mom.mes.service.impl.MesInspectionEventProjection;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.Objects;
import java.util.Set;

/** 复用 MES 质量事件与生产时段，为原派工核对首件异常从判定到实际恢复的进展。 */
@Service
@RequiredArgsConstructor
public class MesFirstInspectionReviewService {
    private static final int PAGE_SIZE = 6;
    private static final String CHANGE_PREFIX = "CHANGE_POINT:";
    private final MesActualFactoryAccessService access;
    private final PermissionService permissions;
    private final MesTaskArrangeMapper arranges;
    private final MesInspectionGenRecordMapper inspections;
    private final MesChangePointHandleMapper changes;
    private final MesFirstInspectionRecovery recovery;
    private final MesInspectionEventProjection projection;

    /** 在同一读视图内核对原工单、派工及首检。游标仅定位更早的记录，打开页面不触发同步或放行。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public MesFirstInspectionReview read(Long arrangeId, String arrangeCode, String taskCode, Long before) {
        String factory = access.require("read");
        Long tenant = TenantContextHolder.getTenantId();
        if (arrangeId == null || arrangeId <= 0 || (before != null && before <= 0)) {
            throw new CheckedException("派工或首检记录编号无效");
        }
        var dispatch = arranges.selectOne(new LambdaQueryWrapper<MesTaskArrangeEntity>()
                .eq(MesTaskArrangeEntity::getTenantId, tenant).eq(MesTaskArrangeEntity::getFactoryCode, factory)
                .eq(MesTaskArrangeEntity::getId, arrangeId).eq(MesTaskArrangeEntity::getCode, arrangeCode)
                .eq(MesTaskArrangeEntity::getTaskCode, taskCode));
        if (dispatch == null || !StringUtils.hasText(dispatch.getProduceTaskCode())) {
            throw new CheckedException("当前派工或工序任务无法核对");
        }
        String operation = dispatch.getProduceTaskCode();
        var records = inspections.dispatchFirstInspections(tenant, factory, taskCode, operation, arrangeCode, before, PAGE_SIZE + 1);
        boolean controlled = records.stream().limit(PAGE_SIZE).anyMatch(r -> !changeInspection(r)) && projection.controlled(operation);
        boolean seeChange = permissions.hasPermission("mesChangePointHandle:show");
        var rows = records.stream().limit(PAGE_SIZE).map(r -> row(dispatch, r, controlled, seeChange)).toList();
        return new MesFirstInspectionReview(tenant.toString(), factory, arrangeId.toString(), arrangeCode, taskCode,
                operation, dispatch.getStatus(), LocalDateTime.now(), rows, records.size() > PAGE_SIZE);
    }

    private static boolean changeInspection(MesInspectionGenRecordEntity row) {
        return row.getSourceRequestId() != null && row.getSourceRequestId().startsWith(CHANGE_PREFIX);
    }

    /** 已接管的普通首检须读取最新应用事件。保全、冲突或后件待应用时不能沿用旧通过。 */
    private MesFirstInspectionReview.Row row(MesTaskArrangeEntity dispatch, MesInspectionGenRecordEntity record,
            boolean controlled, boolean seeChange) {
        String state = "LEGACY";
        String status = record.getGateStatus();
        String result = record.getInspectionResult();
        LocalDateTime checked = record.getLastSyncTime();
        Integer total = record.getQmsTotalNum();
        Integer handled = record.getQmsHandleNum();
        Integer usable = record.getQmsUsableNum();
        MesFirstInspectionReview.Change change = null;
        if (changeInspection(record)) {
            if (seeChange) {
                change = change(dispatch, record);
            }
        } else if (controlled) {
            var resolved = projection.resolve(record, true, null, null, null);
            projection.attach(record, resolved);
            var current = projection.item(record, resolved.task());
            state = resolved.status();
            status = current.getGateStatus();
            result = current.getInspectionResult();
            checked = current.getLastSyncTime();
            total = current.getQmsTotalNum();
            handled = current.getQmsHandleNum();
            usable = current.getQmsUsableNum();
        }
        boolean quantitiesKnown = record.getInspectionId() != null && checked != null
                && ("ACTIVE".equals(state) || "LEGACY".equals(state))
                && status != null && Set.of("FAILED", "PENDING", "PASSED").contains(status);
        return new MesFirstInspectionReview.Row(record.getId().toString(), Objects.toString(record.getInspectionId(), null),
                record.getSourceRequestId(), record.getRuleName(), status, result, state, checked,
                quantitiesKnown ? total : null, quantitiesKnown ? handled : null, quantitiesKnown ? usable : null, change);
    }

    private MesFirstInspectionReview.Change change(MesTaskArrangeEntity dispatch, MesInspectionGenRecordEntity record) {
        var event = changes.selectOne(new LambdaQueryWrapper<MesChangePointHandleEntity>()
                .eq(MesChangePointHandleEntity::getTenantId, dispatch.getTenantId())
                .eq(MesChangePointHandleEntity::getFactoryCode, dispatch.getFactoryCode())
                .eq(MesChangePointHandleEntity::getTaskCode, dispatch.getTaskCode())
                .eq(MesChangePointHandleEntity::getProduceTaskCode, dispatch.getProduceTaskCode())
                .eq(MesChangePointHandleEntity::getInspectionRecordId, record.getId())
                .eq(MesChangePointHandleEntity::getEventCode, record.getSourceRequestId().substring(CHANGE_PREFIX.length())));
        if (event == null || (StringUtils.hasText(event.getArrangeCode()) && !dispatch.getCode().equals(event.getArrangeCode()))
                || !Objects.equals(event.getInspectionId(), record.getInspectionId())) {
            return null;
        }
        // 责任人取原单分派或待审名单。流转到下一阶段后不沿用上一阶段的人员。
        String assignedNames = switch (Objects.toString(event.getStatus(), "")) {
            case "0", "A" -> event.getAssignedUserNames();
            case "V" -> event.getVerifierUserNames();
            case "R" -> event.getReleaseApproverUserNames();
            default -> null;
        };
        return recovery.read(dispatch, event, assignedNames);
    }
}
