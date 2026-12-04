package com.kitex.mom.qms.dto;

import cn.hutool.json.JSONConfig;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kitex.mom.qms.entity.QmsBadInfoDetailEntity;
import com.kitex.mom.qms.entity.QmsBadInfoEntity;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;

/**
 * 与MES永久回执共用的MRB决策证据，不含后续执行推进的可变状态。
 */
public final class QmsMesCaseDecisionSnapshot {
    private static final ObjectMapper SNAPSHOTS = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

    private QmsMesCaseDecisionSnapshot() {
    }

    /**
     * 新冻结的NG预计完成时间使用数据库本地时间。旧转运沿原始字节合同。
     */
    public static String of(QmsBadInfoEntity ncr, QmsBadInfoDetailEntity detail) {
        var evidence = new LinkedHashMap<String, Object>();
        evidence.put("ncr", ncr.getId());
        evidence.put("detail", detail.getId());
        evidence.put("key", detail.getMesDecisionKey());
        evidence.put("case", ncr.getResourceTaskId());
        evidence.put("quantity", detail.getJudgeNum());
        evidence.put("action", detail.getHandleResult());
        evidence.put("reason", detail.getHandleRemark());
        evidence.put("decider", detail.getHandlePersonId());
        evidence.put("file", detail.getHandleFile());
        evidence.put("expected", detail.getExpectedCompletionTime());
        if (usesPublishedTime(ncr.getResourceType()) || "MES_REWORK_COMPONENT".equals(ncr.getResourceType())) {
            // 明确文本避免Hutool将本地计划时间转为依赖JVM时区的毫秒。
            var expected = detail.getExpectedCompletionTime();
            evidence.put("expected", expected == null ? null : expected.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
        }
        evidence.put("concessionUnrestricted", detail.getMesConcessionUnrestricted());
        evidence.put("deciderId", detail.getMesDeciderUserId());
        if ("MES_PRODUCTION_NG".equals(ncr.getResourceType())) {
            evidence.put("version", "QMS_PRODUCTION_NG_DECISION_V1");
            evidence.put("origin", "PRODUCTION_NG");
            // 无附件的合法放行/报废也明确file:null，不能因默认配置丢失固定字段。
            return new JSONObject(evidence, JSONConfig.create().setIgnoreNullValue(false)).toString();
        }
        if ("MES_TRANSFORM_NG".equals(ncr.getResourceType())) {
            evidence.put("version", "QMS_TRANSFORM_NG_DECISION_V1");
            evidence.put("origin", "TRANSFORM_NG");
            return new JSONObject(evidence, JSONConfig.create().setIgnoreNullValue(false)).toString();
        }
        if ("MES_REWORK_COMPONENT".equals(ncr.getResourceType())) {
            evidence.put("version", "QMS_REWORK_COMPONENT_DECISION_V1");
            evidence.put("origin", "REWORK_COMPONENT");
            return new JSONObject(evidence, JSONConfig.create().setIgnoreNullValue(false)).toString();
        }
        return JSONUtil.toJsonStr(evidence);
    }

    /** 这两类案件存在已冻结的旧毫秒时间，需要向执行端传原快照。 */
    public static boolean usesPublishedTime(String resourceType) {
        return "MES_PRODUCTION_NG".equals(resourceType) || "MES_TRANSFORM_NG".equals(resourceType);
    }

    /**
     * 校验已从QMS原决策待办取得的正文。旧时间数字保留原文，其授权由数据库校验原发布和冻结回执。
     * @param ncr 已核组织的原NCR
     * @param detail 当前不可变的已发布分类决策
     * @param published 该决策持久化的原文
     * @return 原文与当前决策的类型、键、数量、处置及签名人员是否一致
     */
    public static boolean matchesPublished(QmsBadInfoEntity ncr, QmsBadInfoDetailEntity detail, String published) {
        String canonical = of(ncr, detail);
        if (canonical.equals(published)) {
            return true;
        }
        if (!usesPublishedTime(ncr.getResourceType()) || published == null || detail.getExpectedCompletionTime() == null) {
            return false;
        }
        try {
            if (!(SNAPSHOTS.readTree(published) instanceof ObjectNode original)) {
                return false;
            }
            if (!matchesExpectedTime(original.remove("expected"), detail.getExpectedCompletionTime())) {
                return false;
            }
            ObjectNode expected = (ObjectNode) SNAPSHOTS.readTree(canonical);
            expected.remove("expected");
            return expected.equals(QmsMesCaseDecisionSnapshot::compareJsonValue, original);
        }
        catch (JsonProcessingException | DateTimeParseException invalidSnapshot) {
            return false;
        }
    }

    private static boolean matchesExpectedTime(JsonNode value, LocalDateTime expected) {
        if (value == null) {
            return false;
        }
        if (value.isIntegralNumber()) {
            return value.canConvertToLong() && value.longValue() > 0;
        }
        return value.isTextual() && expected.equals(LocalDateTime.parse(value.textValue().replace(' ', 'T')));
    }

    private static int compareJsonValue(JsonNode left, JsonNode right) {
        if (left.isNumber() && right.isNumber()) {
            return left.decimalValue().compareTo(right.decimalValue());
        }
        return left.equals(right) ? 0 : 1;
    }
}
