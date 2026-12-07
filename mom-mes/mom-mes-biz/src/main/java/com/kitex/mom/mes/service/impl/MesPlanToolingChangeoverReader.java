package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.component.PermissionService;
import com.kitex.mom.mes.dto.MesPlanToolingExecution.Changeover;
import com.kitex.mom.mes.entity.MesChangeoverAttributionEntity;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.mapper.MesChangeoverAttributionMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;

/** 在已核对的原派工上读取实际换型归属，复用 MES 归属审核的原事实规则。 */
@Component
@RequiredArgsConstructor
public class MesPlanToolingChangeoverReader {

    private static final int CASE_LIMIT = 64;

    private final PermissionService permissions;
    private final MesChangeoverAttributionMapper cases;
    private final MesChangeoverAttributionFactsReader factsReader;

    /**
     * 调用方已核对原工单、工序、派工和工厂访问权，并在同一读事务中使用该结果。
     * 每笔生效归属独立重采，待审或撤销的案件只返回阶段和案件编号。
     *
     * @param dispatch 已按原工单及工序定位的实际派工
     * @return 当前派工换型归属和经验证的计时摘要，超过核验上限时整体返回待核
     */
    public List<Changeover> read(MesTaskArrangeEntity dispatch) {
        if (!permissions.hasPermission("mesTaskArrange:show")
                || !permissions.hasPermission("mesChangeoverAttribution:view")) {
            return List.of(state("HIDDEN", null));
        }
        if (TenantContextHolder.getTenantSkip() || Boolean.TRUE.equals(FactoryContextHolder.getFactorySkip())
                || dispatch.getId() == null || dispatch.getId() <= 0
                || !Objects.equals(dispatch.getTenantId(), TenantContextHolder.getTenantId())
                || !Objects.equals(dispatch.getFactoryCode(), FactoryContextHolder.getFactoryCode())) {
            return List.of(state("UNVERIFIED", null));
        }
        if (!cases.attributionEvidenceInstalled()) {
            return List.of(state("UNAVAILABLE", null));
        }
        var rows = cases.selectList(new LambdaQueryWrapper<MesChangeoverAttributionEntity>()
                .select(MesChangeoverAttributionEntity::getId, MesChangeoverAttributionEntity::getCaseType,
                        MesChangeoverAttributionEntity::getStatus, MesChangeoverAttributionEntity::getExecutionId,
                        MesChangeoverAttributionEntity::getArrangeCode, MesChangeoverAttributionEntity::getTaskCode,
                        MesChangeoverAttributionEntity::getProduceTaskCode, MesChangeoverAttributionEntity::getOriginalCaseId,
                        MesChangeoverAttributionEntity::getVoidedByCaseId, MesChangeoverAttributionEntity::getBasisFingerprint)
                .eq(MesChangeoverAttributionEntity::getTenantId, dispatch.getTenantId())
                .eq(MesChangeoverAttributionEntity::getFactoryCode, dispatch.getFactoryCode())
                .eq(MesChangeoverAttributionEntity::getArrangeId, dispatch.getId())
                .in(MesChangeoverAttributionEntity::getStatus, "APPROVED", "PENDING", "VOIDED", "STALE")
                .orderByAsc(MesChangeoverAttributionEntity::getId)
                .last("LIMIT " + (CASE_LIMIT + 1)));
        if (rows.size() > CASE_LIMIT || rows.stream().anyMatch(row -> !sameDispatch(row, dispatch))) {
            return List.of(state("UNVERIFIED", null));
        }
        return summarize(rows, dispatch);
    }

    private List<Changeover> summarize(List<MesChangeoverAttributionEntity> rows, MesTaskArrangeEntity dispatch) {
        if (rows.isEmpty()) {
            return List.of(state("NONE", null));
        }
        var originals = rows.stream().filter(row -> "ASSIGN".equals(row.getCaseType())).toList();
        var revocations = rows.stream().filter(row -> "REVOKE".equals(row.getCaseType())).toList();
        if (originals.isEmpty() || revocations.stream().anyMatch(revocation -> originals.stream()
                .noneMatch(original -> Objects.equals(original.getId(), revocation.getOriginalCaseId())))) {
            return List.of(state("UNVERIFIED", null));
        }
        return originals.stream().map(original -> summarizeCase(original, revocations, dispatch)).toList();
    }

    private Changeover summarizeCase(MesChangeoverAttributionEntity original, List<MesChangeoverAttributionEntity> revocations,
            MesTaskArrangeEntity dispatch) {
        var related = revocations.stream().filter(row -> Objects.equals(row.getOriginalCaseId(), original.getId())).toList();
        if (related.size() > 1 || related.stream().anyMatch(row -> !Objects.equals(row.getExecutionId(), original.getExecutionId()))) {
            return state("UNVERIFIED", original);
        }
        var revocation = related.isEmpty() ? null : related.get(0);
        if ("APPROVED".equals(original.getStatus())) {
            // 待审撤销使原归属成为争议，沿用 APS 实绩原有的不采信规则。
            if (original.getVoidedByCaseId() != null
                    || (revocation != null && !"PENDING".equals(revocation.getStatus()))) {
                return state("UNVERIFIED", original);
            }
            return revocation == null ? source(original, dispatch) : state("PENDING", revocation);
        }
        if ("PENDING".equals(original.getStatus()) && revocation == null) {
            return state("PENDING", original);
        }
        if ("VOIDED".equals(original.getStatus()) && revocation != null
                && "APPROVED".equals(revocation.getStatus())
                && Objects.equals(revocation.getId(), original.getVoidedByCaseId())) {
            return state("REVOKED", revocation);
        }
        return state("UNVERIFIED", original);
    }

    /** 以原审核相同的校验重采计时和设备原件，并比对冻结的归属基线。 */
    private Changeover source(MesChangeoverAttributionEntity original, MesTaskArrangeEntity dispatch) {
        var id = original.getExecutionId();
        if (id == null || id <= 0) {
            return state("UNVERIFIED", original);
        }
        try {
            var facts = factsReader.read(id, dispatch.getId(), dispatch.getFactoryCode(), false);
            String basis = original.getBasisFingerprint();
            if (!Boolean.TRUE.equals(facts.preview().getEligible()) || basis == null
                    || !basis.equals(facts.preview().getExpectedFingerprint())) {
                return state("UNVERIFIED", original);
            }
            var execution = facts.source();
            return new Changeover("APPROVED", original.getId().toString(), execution.getId().toString(),
                    execution.getFromToolingCode(), execution.getToToolingCode(), execution.getStartedTime(),
                    execution.getCompletedTime(), execution.getDurationSeconds());
        } catch (CheckedException unavailable) {
            // 原审批可以查到，但计时或设备原件已经无法复核；不返回旧快照里的计时。
            return state("UNVERIFIED", original);
        }
    }

    private static boolean sameDispatch(MesChangeoverAttributionEntity row, MesTaskArrangeEntity dispatch) {
        return Objects.equals(row.getArrangeCode(), dispatch.getCode())
                && Objects.equals(row.getTaskCode(), dispatch.getTaskCode())
                && Objects.equals(row.getProduceTaskCode(), dispatch.getProduceTaskCode());
    }

    private static Changeover state(String label, MesChangeoverAttributionEntity row) {
        return new Changeover(label, row == null ? null : Objects.toString(row.getId(), null), null,
                null, null, null, null, null);
    }
}
