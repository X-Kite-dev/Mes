package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.mapper.MesTaskArrangeMapper;
import com.kitex.mom.mes.mapper.MesTaskMapper;
import com.kitex.mom.mes.mapper.MesTaskReportMapper;
import com.kitex.mom.mes.service.MesProduceTaskService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** 在正式逐件返工下达时，按同一已批准工程节点继承原报工的工装选件及计量规则。 */
@Component
@RequiredArgsConstructor
class MesPieceReworkInitialTooling {

    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    private static final int LIFE_SCALE = 6;

    private final MesPieceReworkExecution pieceRework;
    private final MesTaskMapper tasks;
    private final MesProduceTaskService operations;
    private final MesTaskArrangeMapper arrangements;
    private final MesTaskReportMapper reports;

    /**
     * 原报工确认真实来源后，只给新工序保存工装和本单预算。
     * 原选择未冻结时留空供开工门禁识别，原件互相矛盾时要求核对来源。
     *
     * @param rework 已锁定的待下达逐件返工工单
     * @param target 本次新生成的返工工序，已填好实际工程节点和本单数量
     */
    void apply(MesTaskEntity rework, MesProduceTaskEntity target) {
        if (!"REWORK".equals(rework.getResourceType()) || blank(rework.getReworkRouteNodeCode())) {
            return;
        }
        var origin = pieceRework.origin(rework);
        if (origin == null) {
            return;
        }
        require(rework.getNoticeNum() != null && BigDecimal.ONE.compareTo(rework.getNoticeNum()) == 0
                        && rework.getReworkRouteNodeCode().equals(target.getSourceRouteNodeCode())
                        && Objects.equals(rework.getReworkProcessCode(), target.getRouteCode()),
                "逐件返工新工序与原批准节点或一件口径不一致");

        Long tenant = rework.getTenantId();
        String factory = rework.getFactoryCode();
        var report = reports.selectOne(new LambdaQueryWrapper<MesTaskReportEntity>()
                .eq(MesTaskReportEntity::getTenantId, tenant)
                .eq(MesTaskReportEntity::getFactoryCode, factory)
                .eq(MesTaskReportEntity::getId, origin.sourceReportId()));
        require(report != null && "EFFECTIVE".equals(report.getStatus())
                        && Objects.equals(rework.getSourceTaskCode(), report.getTaskCode())
                        && Objects.equals(rework.getSourceProduceTaskCode(), report.getProduceTaskCode())
                        && !blank(report.getArrangeCode())
                        && Objects.equals(rework.getMatCode(), report.getMatCode()),
                "逐件返工缺少同工厂有效原报工以及实际工装来源派工");

        var original = operations.getOne(new LambdaQueryWrapper<MesProduceTaskEntity>()
                .eq(MesProduceTaskEntity::getTenantId, tenant)
                .eq(MesProduceTaskEntity::getFactoryCode, factory)
                .eq(MesProduceTaskEntity::getTaskCode, report.getTaskCode())
                .eq(MesProduceTaskEntity::getCode, report.getProduceTaskCode()));
        require(original != null, "逐件返工的原实际工序不存在");
        if (blank(original.getPlannedToolingCodes()) && blank(original.getToolingAllocationSnapshot())
                && blank(original.getToolingLifeUsageSnapshot())) {
            return;
        }
        // 无工装的原 APS 记录有空数组与空对象；这种事实不能转成一次工装预占。
        ObjectNode oldAllocation = document(original.getToolingAllocationSnapshot());
        ObjectNode oldUsage = document(original.getToolingLifeUsageSnapshot());
        if (blank(original.getPlannedToolingCodes()) && oldAllocation.path("selected").isArray()
                && oldAllocation.path("selected").isEmpty() && oldUsage.isEmpty()) {
            return;
        }
        require(!blank(original.getPlannedToolingCodes()),
                "原实际工序的选件与寿命快照不一致，请核对原排程");

        var source = tasks.selectOne(new LambdaQueryWrapper<MesTaskEntity>()
                .eq(MesTaskEntity::getTenantId, tenant)
                .eq(MesTaskEntity::getFactoryCode, factory)
                .eq(MesTaskEntity::getCode, report.getTaskCode()));
        var arrange = arrangements.selectOne(new LambdaQueryWrapper<MesTaskArrangeEntity>()
                .eq(MesTaskArrangeEntity::getTenantId, tenant)
                .eq(MesTaskArrangeEntity::getFactoryCode, factory)
                .eq(MesTaskArrangeEntity::getTaskCode, report.getTaskCode())
                .eq(MesTaskArrangeEntity::getProduceTaskCode, report.getProduceTaskCode())
                .eq(MesTaskArrangeEntity::getCode, report.getArrangeCode()));
        require(source != null && source.getEngineeringReleaseId() != null && source.getEngineeringReleaseId() > 0
                        && !blank(source.getEngineeringContentHash())
                        && Objects.equals(source.getEngineeringReleaseId(), rework.getEngineeringReleaseId())
                        && Objects.equals(source.getEngineeringContentHash(), rework.getEngineeringContentHash())
                        && Objects.equals(source.getMatCode(), rework.getMatCode())
                        && arrange != null
                        && Objects.equals(target.getProcessRouteCode(), original.getProcessRouteCode())
                        && Objects.equals(target.getRouteCode(), original.getRouteCode())
                        && Objects.equals(target.getSourceRouteNodeCode(), original.getSourceRouteNodeCode())
                        && Objects.equals(target.getSourceRouteNodeCode(), arrange.getSourceRouteNodeCode())
                        && Objects.equals(original.getPlannedToolingCodes(), arrange.getPlannedToolingCodes()),
                "原派工工装未证明为同一批准工程节点，不能从今日目录猜配返工工装");

        // 两份原快照共同证明实际使用派工引用的同一件工装；已分配份额不作为新单预算。
        new MesDispatchToolingBudget(original);
        MesDispatchToolingBudget.verifySource(original, arrange);
        freezeSelection(original, target, oldAllocation, oldUsage);
    }

    /** 按原计量规则重新生成本单预算，并排除旧计划的时间、累计使用量及寿命预占。 */
    private void freezeSelection(MesProduceTaskEntity original, MesProduceTaskEntity target,
            ObjectNode oldAllocation, ObjectNode oldUsage) {
        var allocation = JSON.createObjectNode();
        allocation.put("verified", true);
        var requirements = oldAllocation.path("requirements");
        require(requirements.isArray(), "原工装未留存冻结要求，请核对原排程");
        allocation.set("requirements", requirements);
        var selected = allocation.putArray("selected");
        var usage = allocation.putObject("lifeUsage");

        for (JsonNode candidate : oldAllocation.path("selected")) {
            String toolingCode = candidate.path("toolingCode").asText();
            var rule = candidate.path("requirementSnapshot");
            String mode = usageMode(rule);
            JsonNode value = rule.path("usageValue");
            BigDecimal unit = value.isMissingNode() || value.isNull() ? BigDecimal.ONE : amount(value);
            require(candidate.path("qualified").asBoolean(false),
                    "原工装[" + toolingCode + "]没有已核定的冻结选件");
            var row = selected.addObject();
            for (String field : List.of("requirementId", "routeCode", "routeNodeCode", "processCode",
                    "toolingCode", "toolingName", "toolingType", "lifeUnit",
                    "calibrationRequired", "compatibleDeviceCodes", "qualified")) {
                if (candidate.has(field)) {
                    row.set(field, candidate.get(field));
                }
            }
            // 明确保存原 APS 的默认计量口径，后续完工只用本单冻结值。
            ObjectNode frozenRule = ((ObjectNode) rule).deepCopy();
            frozenRule.put("usageMode", mode);
            frozenRule.put("usageValue", unit);
            row.set("requirementSnapshot", frozenRule);
            usage.put(toolingCode, budget(mode, unit, original.getNoticeNum(), target.getNoticeNum(),
                    amount(oldUsage.path(toolingCode))));
        }

        target.setPlannedToolingCodes(original.getPlannedToolingCodes());
        target.setPlannedToolingNames(original.getPlannedToolingNames());
        target.setToolingAllocationSnapshot(allocation.toString());
        target.setToolingLifeUsageSnapshot(usage.toString());
    }

    private String usageMode(JsonNode rule) {
        String mode = rule.path("usageMode").asText("FIXED").toUpperCase(Locale.ROOT);
        return mode.isBlank() ? "FIXED" : mode;
    }

    /**
     * FIXED 在这道新工序预占一次。按产量使用冻结单位用量，按小时从原工序总预占折算单件预算。
     * 第二次完成同一返工工序时，由实际用时结算及原固定流水另行保护。
     */
    private BigDecimal budget(String mode, BigDecimal unit, BigDecimal originalQuantity, BigDecimal quantity,
            BigDecimal originalUsage) {
        BigDecimal result = switch (mode) {
            case "FIXED" -> {
                require(originalUsage.compareTo(unit) == 0, "固定工装原预占与冻结次数不符");
                yield unit;
            }
            case "PER_QUANTITY" -> {
                require(originalUsage.compareTo(unit.multiply(originalQuantity).setScale(LIFE_SCALE, RoundingMode.CEILING)) == 0,
                        "按产量工装原预占与冻结单位用量不符");
                yield unit.multiply(quantity).setScale(LIFE_SCALE, RoundingMode.CEILING);
            }
            case "PER_HOUR" -> originalUsage.multiply(quantity).divide(originalQuantity, LIFE_SCALE, RoundingMode.CEILING);
            default -> throw new CheckedException("原工装计量方式无法用于逐件返工");
        };
        BigDecimal exact = result.stripTrailingZeros();
        require(result.signum() > 0 && exact.scale() <= LIFE_SCALE && exact.precision() - exact.scale() <= 14,
                "返工工装寿命预算超出账本精度");
        return result;
    }

    private BigDecimal amount(JsonNode value) {
        try {
            var amount = new BigDecimal(value.asText());
            require(amount.signum() > 0, "工装冻结寿命用量应为正数");
            return amount;
        } catch (NumberFormatException invalid) {
            throw new CheckedException("原工装冻结寿命不是有效十进制数", invalid);
        }
    }

    private ObjectNode document(String source) {
        if (!blank(source)) {
            try {
                if (JSON.readTree(source) instanceof ObjectNode value) {
                    return value;
                }
            } catch (JsonProcessingException invalid) {
                throw new CheckedException("原实际工装冻结快照不能解析", invalid);
            }
        }
        throw new CheckedException("原实际工装缺少完整冻结快照，请核对原排程");
    }

    private boolean blank(String data) {
        return data == null || data.isBlank();
    }

    private void require(boolean condition, String message) {
        if (!condition) {
            throw new CheckedException(message);
        }
    }
}
