package com.kitex.mom.mes.support;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.dto.MesQualityGateDecision;
import com.kitex.mom.mes.dto.MesQualityGateItemDTO;
import com.kitex.mom.mes.entity.MesTaskReportEntity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/**
 * 生成可跨报工、成品入库和WMS实物持续传递的QMS判定证据。
 *
 * <p>证据记录当次普通检验阶段与实际参与判定的任务。适用阶段已核定时，即使尚无任务也会保留阶段。
 */
public final class MesQualityEvidenceSupport {

    private static final int MAX_QUALITY_TASK_COUNT = 1000;
    private static final int MAX_EVIDENCE_BYTES = 1024 * 1024;
    private static final ObjectMapper READER = new ObjectMapper()
            .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);

    private MesQualityEvidenceSupport() {
    }

    /**
     * 将一次质量门判定规范化为稳定快照和SHA-256指纹。
     */
    public static Evidence capture(MesQualityGateDecision decision) {
        if (decision == null || StrUtil.isBlank(decision.getGateMode())) {
            throw new CheckedException("质量门判定缺少模式，不能冻结质量证据");
        }
        List<MesQualityGateItemDTO> items =
                new ArrayList<>(decision.getItems() == null ? List.of() : decision.getItems());
        items.sort(
                Comparator.comparing(
                                MesQualityGateItemDTO::getRecordId,
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(
                                MesQualityGateItemDTO::getInspectionId,
                                Comparator.nullsLast(Comparator.naturalOrder())));

        LinkedHashSet<Long> taskIds = new LinkedHashSet<>();
        List<Map<String, Object>> taskFacts = new ArrayList<>();
        for (MesQualityGateItemDTO item : items) {
            if (item.getInspectionId() == null) {
                if (!"NONE".equals(decision.getGateMode())
                        && Boolean.TRUE.equals(decision.getPassed())) {
                    throw new CheckedException("质量门存在未生成QMS任务的证据，不能形成可逆向来源");
                }
                continue;
            }
            taskIds.add(item.getInspectionId());
            if (taskIds.size() > MAX_QUALITY_TASK_COUNT) {
                throw new CheckedException("单次报工关联QMS任务超过1000条，请拆分报工后重试");
            }
            Map<String, Object> fact = new LinkedHashMap<>();
            fact.put("recordId", item.getRecordId());
            fact.put("inspectionId", item.getInspectionId());
            fact.put("sourceRequestId", item.getSourceRequestId());
            fact.put("taskCode", item.getTaskCode());
            fact.put("produceTaskCode", item.getProduceTaskCode());
            fact.put("inspectionType", item.getInspectionType());
            fact.put("inspectionStatus", item.getInspectionStatus());
            fact.put("inspectionResult", item.getInspectionResult());
            fact.put("gateStatus", item.getGateStatus());
            fact.put("qmsTotalNum", item.getQmsTotalNum());
            fact.put("qmsUsableNum", item.getQmsUsableNum());
            fact.put("qmsHandleNum", item.getQmsHandleNum());
            fact.put("qmsHandleResult", item.getQmsHandleResult());
            fact.put("lastSyncTime", item.getLastSyncTime());
            if (item.getQualityEventState() != null) {
                fact.put("qualityEventId", item.getQualityEventId());
                fact.put("qualityEventSequence", item.getQualityEventSequence());
                fact.put("qualityEventFingerprint", item.getQualityEventFingerprint());
                fact.put("qualityEventVersion", item.getQualityEventVersion());
                fact.put("qualityEventState", item.getQualityEventState());
                fact.put("qualityBlockedEventId", item.getQualityBlockedEventId());
            }
            taskFacts.add(fact);
        }
        if (!"NONE".equals(decision.getGateMode())
                && Boolean.TRUE.equals(decision.getPassed())
                && !items.isEmpty()
                && taskIds.isEmpty()) {
            throw new CheckedException("质量门未关联具体QMS任务，不能形成可逆向质量来源");
        }

        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put(
                "version",
                items.stream().anyMatch(i -> i.getQualityEventState() != null)
                        ? "MES_QMS_EVIDENCE_V2"
                        : "MES_QMS_EVIDENCE_V1");
        snapshot.put("gateMode", decision.getGateMode());
        snapshot.put("phase", decision.getPhase());
        snapshot.put("passed", decision.getPassed());
        snapshot.put("message", decision.getMessage());
        snapshot.put("tasks", taskFacts);
		if (decision.getApplicableStages() != null) {
			snapshot.put("applicableStages", decision.getApplicableStages());
		}
        String snapshotJson = JSONUtil.toJsonStr(snapshot);
        if (snapshotJson.getBytes(StandardCharsets.UTF_8).length > MAX_EVIDENCE_BYTES) {
            throw new CheckedException("单次报工质量证据超过1MB，请拆分报工后重试");
        }
        return new Evidence(JSONUtil.toJsonStr(taskIds), sha256(snapshotJson), snapshotJson);
    }

    /**
     * 回读报工原件最新留存的任务清单，同时核对快照声明的工单与工序。
     * 旧复检依据可缺工单编码，但已明确记录的来源不能与所选报工冲突。
     */
    public static List<TaskReference> reportTasks(MesTaskReportEntity report) {
        try {
            var references = readTasks(report.getQualityEvidenceSnapshot(), report.getQualityEvidenceFingerprint(),
                    report.getQualityTaskIds());
            for (var reference : references) {
                if ((StrUtil.isNotBlank(reference.taskCode()) && !reference.taskCode().equals(report.getTaskCode()))
                        || (StrUtil.isNotBlank(reference.operationCode())
                        && !reference.operationCode().equals(report.getProduceTaskCode()))) {
                    throw new CheckedException("质量依据中的工单或工序不一致");
                }
            }
            return references;
        } catch (CheckedException invalid) {
            throw new CheckedException("报工[" + report.getId() + "]" + invalid.getMessage(), invalid);
        }
    }

    /**
     * 回读报工留存的判定。先验原文指纹，再核独立保存的任务集合；未留存与已核实的空集合需分别处理。
     * @return 当次实际引用的任务，顺序与原快照一致
     */
    public static List<TaskReference> readTasks(String snapshot, String fingerprint, String idsJson) {
        if (snapshot == null || idsJson == null || snapshot.getBytes(StandardCharsets.UTF_8).length > MAX_EVIDENCE_BYTES
                || !sha256(snapshot).equals(fingerprint)) {
            throw new CheckedException("原报工质量依据缺失或指纹不符");
        }
        try {
            JsonNode root = READER.readTree(snapshot);
            JsonNode ids = READER.readTree(idsJson);
            if (root == null || !Set.of("MES_QMS_EVIDENCE_V1", "MES_QMS_EVIDENCE_V2").contains(root.path("version").asText(""))
                    || !root.path("tasks").isArray() || ids == null || !ids.isArray() || ids.size() > MAX_QUALITY_TASK_COUNT) {
                throw new CheckedException("原报工质量依据版本或任务清单无法核实");
            }
            Set<Long> declared = new HashSet<>();
            for (JsonNode id : ids) {
                if (!declared.add(evidenceId(id))) {
                    throw new CheckedException("原报工质量任务清单重复");
                }
            }
            Set<Long> referenced = new HashSet<>();
            List<TaskReference> tasks = new ArrayList<>();
            for (JsonNode item : root.path("tasks")) {
                long inspection = evidenceId(item.path("inspectionId"));
                Long record = item.hasNonNull("recordId") ? evidenceId(item.get("recordId")) : null;
                referenced.add(inspection);
                tasks.add(new TaskReference(inspection, record, item.path("sourceRequestId").asText(null),
                        item.path("taskCode").asText(null), item.path("produceTaskCode").asText(null),
                        item.path("inspectionType").asText(null), item.path("gateStatus").asText(null)));
            }
            if (!referenced.equals(declared)) {
                throw new CheckedException("原报工质量任务清单与判定快照不一致");
            }
            return List.copyOf(tasks);
        } catch (JsonProcessingException invalid) {
            throw new CheckedException("原报工质量依据无法解析");
        }
    }

    /** 原协议将任务和记录主键写成 JSON 整数；按 bigint 原值读取，避免经过浮点数。 */
    private static long evidenceId(JsonNode value) {
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() <= 0) {
            throw new CheckedException("原报工质量依据含无效任务或记录主键");
        }
        return value.longValue();
    }

    /**
     * @param inspectionId 原 QMS 任务
     * @param recordId MES 报检记录，返工复检等来源可空
     * @param requestId 原报检请求号
     * @param taskCode 当次报检的工单
     * @param operationCode 当次报检的工序任务
     * @param stage 检验阶段
     * @param gateStatus 当时的质量门判定
     */
    public record TaskReference(long inspectionId, Long recordId, String requestId, String taskCode,
                                String operationCode, String stage, String gateStatus) {
    }

    private static String sha256(String value) {
        try {
            byte[] bytes =
                    MessageDigest.getInstance("SHA-256")
                            .digest(value.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("当前JVM不支持SHA-256", exception);
        }
    }

    /**
     * 规范化后的质量任务集合、指纹和完整快照。
     */
    public record Evidence(String taskIdsJson, String fingerprint, String snapshotJson) {
    }
}
