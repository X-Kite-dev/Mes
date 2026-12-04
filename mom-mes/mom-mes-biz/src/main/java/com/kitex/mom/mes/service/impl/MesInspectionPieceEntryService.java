package com.kitex.mom.mes.service.impl;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

import com.fasterxml.jackson.databind.*;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.dto.*;
import com.kitex.mom.mes.dto.MesInspectionPieceEntryDTO.*;
import com.kitex.mom.mes.mapper.*;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** QMS核对实际受检样本的入站事实；原工单/工程及实际组织全部由MES原记录证明。 */
@Service
@RequiredArgsConstructor
public class MesInspectionPieceEntryService {
    private static final ObjectMapper JSON =
            new ObjectMapper()
                    .findAndRegisterModules()
                    .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    private final MesQmsInspectionCommandMapper commands;
    private final MesInspectionProductionBasisService production;
    private final MesInspectionPieceEntryMapper entries;
    private final MesWorkpieceTimeMapper time;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public View query(Query q) {
        MesQualityGateSourceEvidence.scope();
        require(
                q != null
                        && q.requestId() != null
                        && q.requestId().length() <= 200
                        && q.commandFingerprint() != null
                        && q.commandFingerprint().matches("[0-9a-f]{64}")
                        && q.operationCode() != null
                        && !q.operationCode().isBlank()
                        && q.operationCode().length() <= 100
                        && q.identifier() != null
                        && q.identifier().matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,99}"),
                "入站核对缺少原来源或合法SN");
        Long tenant = TenantContextHolder.getTenantId();
        String factory = FactoryContextHolder.getFactoryCode();
        var command = commands.original(tenant, q.requestId());
        require(
                command != null && q.commandFingerprint().equals(command.getCommandFingerprint()),
                "原报检命令不存在或指纹不符");
        var context =
                production.query(
                        new MesInspectionProductionBasisDTO.Query(
                                q.requestId(),
                                q.operationCode(),
                                command.getCommandSnapshot(),
                                q.commandFingerprint()));
        if (!Set.of("FROZEN", "PARTIAL").contains(context.availability()))
            return view(q, context, "PRODUCTION_BASIS_UNAVAILABLE", null);
        if (!MesWorkpieceEntrySources.available(time))
            return view(q, context, "SCHEMA_UNAVAILABLE", null);
        // 按原报检命令追溯首轮入站；重新完工属于另外一份质量收件。
        int timerSchema = time.reworkAttemptSchema();
        require(timerSchema >= 0, "工件计时轮次目录或访问授权不完整");
        var candidates = timerSchema == 1
                ? entries.initialCandidates(tenant, factory, context.orderCode(), context.operationCode(), q.identifier())
                : entries.candidates(tenant, factory, context.orderCode(), context.operationCode(), q.identifier());
        if (candidates.isEmpty()) return view(q, context, "NOT_RECORDED", null);
        if (candidates.size() > 1) return view(q, context, "AMBIGUOUS", null);
        var session = candidates.get(0);
        require(
                Objects.equals(tenant, session.getTenantId())
                        && factory.equals(session.getFactoryCode())
                        && context.orderCode().equals(session.getTaskCode())
                        && context.operationCode().equals(session.getProduceTaskCode())
                        && q.identifier().equals(session.getIdentifier()),
                "入站候选与实际受检工单工序不符");
        var original = entries.original(tenant, factory, session.getArrangeId(), session.getId());
        require(original != null, "原入站事实缺失或不唯一，禁止补造匹配");
        var checked = MesWorkpieceEntrySources.verify(JSON, original, session);
        var raw = checked.raw();
        require(
                eq(raw, "taskId", context.orderId())
                        && eq(raw, "sourceRouteNodeCode", context.routeNodeCode())
                        && eq(raw, "engineeringReleaseId", context.engineeringReleaseId())
                        && eq(raw, "engineeringContentHash", context.engineeringHash())
                        && raw.path("engineeringBundleSnapshot").isTextual()
                        && sha(raw.path("engineeringBundleSnapshot").textValue())
                                .equals(context.engineeringHash()),
                "入站原工程版本或稳定节点与受检冻结依据不符");
        assertBirth(raw, context.orderId(), context.tenantId(), factory);
        return view(q, context, "MATCHED", checked.summary());
    }

    /** 按QMS永久收件绑定的返工轮次核对实际到站会话。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ReworkObservation reworkObservation(ReworkQuery query) {
        MesQualityGateSourceEvidence.scope();
        require(query != null
                        && query.sourceRequestId() != null
                        && query.sourceRequestId().length() <= 200
                        && query.sourceRequestId().startsWith("REWORK-REINSPECTION:")
                        && query.identifier() != null
                        && query.identifier().matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,99}"),
                "返工复检取证缺少原收件或合法规范码");
        long inspection = primary(query.inspectionId());
        Long sessionKey = query.sessionId() == null ? null : primary(query.sessionId());
        Long tenant = TenantContextHolder.getTenantId();
        String factory = FactoryContextHolder.getFactoryCode();
        if (!entries.reworkObservationInstalled() || !MesWorkpieceEntrySources.available(time)) {
            return reworkView(query, tenant, factory, "SCHEMA_UNAVAILABLE", null, null);
        }

        var attempt = entries.reworkAttempt(tenant, factory, inspection, query.sourceRequestId(), query.identifier());
        if (attempt == null) {
            return reworkView(query, tenant, factory, "SOURCE_UNAVAILABLE", null, null);
        }
        int timerSchema = time.reworkAttemptSchema();
        require(timerSchema >= 0, "工件计时轮次目录或访问授权不完整");
        if (attempt.completionVersion() > 0 && timerSchema != 1) {
            return reworkView(query, tenant, factory, "SCHEMA_UNAVAILABLE", null, null);
        }

        long arrange = primary(attempt.arrangeId());
        var candidates = entries.reworkCandidates(tenant, factory, primary(attempt.taskId()), arrange,
                attempt.taskCode(), attempt.produceTaskCode(), query.identifier(),
                timerSchema == 1, attempt.completionVersion(), sessionKey);
        if (candidates.isEmpty()) {
            return reworkView(query, tenant, factory, "NOT_RECORDED", attempt, null);
        }
        if (candidates.size() > 1) {
            return reworkView(query, tenant, factory, "AMBIGUOUS", attempt, null);
        }
        var session = candidates.get(0);
        require(Objects.equals(tenant, session.getTenantId())
                        && factory.equals(session.getFactoryCode())
                        && Objects.equals(arrange, session.getArrangeId())
                        && attempt.taskCode().equals(session.getTaskCode())
                        && attempt.produceTaskCode().equals(session.getProduceTaskCode())
                        && query.identifier().equals(session.getIdentifier())
                        && Objects.requireNonNullElse(session.getCompletionVersion(), 0) == attempt.completionVersion()
                        && (sessionKey == null || sessionKey.equals(session.getId())),
                "返工入站与实际复检收件轮次不符");
        var original = entries.original(tenant, factory, arrange, session.getId());
        require(original != null, "返工入站缺少唯一原START来源");
        var checked = MesWorkpieceEntrySources.verify(JSON, original, session);
        require(eq(checked.raw(), "taskId", attempt.taskId()) && eq(checked.raw(), "resourceType", "REWORK"),
                "返工到站来源与原报工工单不符");
        assertBirth(checked.raw(), attempt.taskId(), tenant.toString(), factory);
        return reworkView(query, tenant, factory, "MATCHED", attempt, checked.summary());
    }

    private static ReworkObservation reworkView(ReworkQuery query, Long tenant, String factory, String status,
            ReworkAttempt attempt, MesWorkpieceTimeDTO.EntrySource entry) {
        return new ReworkObservation(MesInspectionPieceEntryDTO.REWORK_SCHEMA, status, tenant.toString(), factory,
                query.inspectionId(), query.sourceRequestId(), query.identifier(), attempt, entry);
    }

    private static long primary(String value) {
        require(value != null && value.matches("[1-9][0-9]{0,18}"), "返工来源编号不合法");
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException invalid) {
            throw new com.kitex.common.core.exception.CheckedException("返工来源编号不合法");
        }
    }

    private static void assertBirth(JsonNode raw, String taskId, String tenant, String factory) {
        require(
                raw.path("taskBirthJson").isTextual()
                        && eq(
                                raw,
                                "taskBirthFingerprint",
                                sha(raw.path("taskBirthJson").textValue())),
                "入站工单出生原文损坏");
        try {
            var birth = JSON.readTree(raw.path("taskBirthJson").textValue());
            require(
                    taskId.equals(birth.path("id").asText())
                            && tenant.equals(birth.path("tenant_id").asText())
                            && eq(birth, "factory_code", factory),
                    "入站工单出生组织或身份不符");
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new com.kitex.common.core.exception.CheckedException("工单出生原文不可解析");
        }
    }

    private static boolean eq(JsonNode raw, String key, String value) {
        return raw.path(key).isTextual() && Objects.equals(raw.path(key).textValue(), value);
    }

    private View view(
            Query q,
            MesInspectionProductionBasisDTO.Evidence context,
            String state,
            MesWorkpieceTimeDTO.EntrySource entry) {
        return new View(
                MesInspectionPieceEntryDTO.SCHEMA,
                state,
                context.tenantId(),
                context.factoryCode(),
                q.identifier(),
                context,
                entry);
    }

    private static String sha(String text) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
