package com.kitex.mom.mes.service.impl;

import com.kitex.mom.mes.dto.MesPhysicalTransformDTO;
import com.kitex.mom.mes.dto.MesPhysicalTransformDTO.OutputMeasurement;
import com.kitex.mom.mes.dto.MesPhysicalTransformDTO.OutputSpecification;
import com.kitex.mom.mes.dto.MesPhysicalTransformSourceBundleDTO;
import com.kitex.mom.mes.enums.ReportModeEnum;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/**
 * 拆分、汇合、转批与位置拆件共用的精确当量分配校验。
 * 只计算既有来源到明确输出的守恒，不记产、不生成条码，也不授予工程/质量资格。
 */
@Component
@RequiredArgsConstructor
public class MesPhysicalTransformPlanner {

    private final MesPhysicalTransformCodec codec;

    /**
     * 核对每源观察指纹、源余量、每输出分配和每位置；调用方须提供完整同范围真实源集合。
     * 计算结果不是执行许可，写事务必须在取得规范锁后重新调用并验证真实冻结工艺。
     */
    public MesPhysicalTransformDTO.Calculation calculate(MesPhysicalTransformDTO.Plan plan,
                                                         MesPhysicalTransformDTO.Policy policy,
                                                         List<MesPhysicalTransformDTO.SourceFact> sources) {
        return calculate(plan, policy, sources, Set.of());
    }

    /**
     * 正式母件续轮使用本次锁内读取的永久板位消费。只读试算没有此资格，仍按完整工程布局核计。
     */
    public MesPhysicalTransformDTO.Calculation calculateFrozen(MesPhysicalTransformDTO.Plan plan,
            MesPhysicalTransformDTO.Policy policy, MesPhysicalTransformSourceBundleDTO bundle) {
        var entries = bundle.getSources();
        Set<String> consumed = Set.of();
        if (MesPhysicalTransformCodec.POLICY_VERSION_V2.equals(policy.getVersion())
                && "DEPANEL".equals(policy.getOperationType())) {
            require(entries.size() == 1 && entries.get(0).getConsumedPositions() != null,
                    "联产拆板须核对同一精确母板的已消费板位");
            var recorded = entries.get(0).getConsumedPositions();
            consumed = new HashSet<>(recorded);
            require(consumed.size() == recorded.size() && policy.getPositionCodes().containsAll(consumed),
                    "已消费板位与母板冻结布局不一致");
        }
        return calculate(plan, policy, entries.stream().map(MesPhysicalTransformSourceBundleDTO.Entry::getSource).toList(),
                consumed);
    }

    /** 合并原有计量规则与服务端已核板位，保留各板位独立的实物量和当量。 */
    private MesPhysicalTransformDTO.Calculation calculate(MesPhysicalTransformDTO.Plan plan,
            MesPhysicalTransformDTO.Policy policy, List<MesPhysicalTransformDTO.SourceFact> sources,
            Set<String> consumedPositions) {
        require(plan != null && policy != null && sources != null && plan.getInputs() != null
                && plan.getOutputs() != null && plan.getAllocations() != null, "投入产出完整正文和来源不能为空");
        var inputs = plan.getInputs();
        var outputs = plan.getOutputs();
		boolean jointOutput = MesPhysicalTransformCodec.POLICY_VERSION_V2.equals(policy.getVersion());
		Map<String, OutputSpecification> specifications = jointOutput
				? policy.getOutputSpecifications().stream()
						.collect(Collectors.toMap(OutputSpecification::getOutputSpecKey, Function.identity()))
				: Map.of();
        require(!inputs.isEmpty() && inputs.size() <= MesPhysicalTransformCodec.MAX_SOURCES
                && !outputs.isEmpty() && outputs.size() <= MesPhysicalTransformCodec.MAX_OUTPUTS
                && !plan.getAllocations().isEmpty()
                && plan.getAllocations().size() <= MesPhysicalTransformCodec.MAX_ALLOCATIONS, "投入产出或分配全集超界");
        require(sources.size() == inputs.size() && sources.stream().map(MesPhysicalTransformDTO.SourceFact::getStockId)
                .distinct().count() == sources.size(), "真实来源全集不完整或重复");
        Map<String, MesPhysicalTransformDTO.SourceFact> bySource = sources.stream()
                .collect(Collectors.toMap(MesPhysicalTransformDTO.SourceFact::getStockId, Function.identity()));
        BigDecimal factor = codec.quantity(policy.getEquivalenceFactor(), false, "当量系数");
        Map<String, BigDecimal> equivalents = new TreeMap<>();
        Map<String, String> remainders = new TreeMap<>();
        Set<String> sourceIdentifiers = new HashSet<>();
        String material = null;
        BigDecimal inputTotal = BigDecimal.ZERO;
        boolean depanel = "DEPANEL".equals(policy.getOperationType());
        for (var input : inputs) {
            require(input != null, "投入行不能为空");
            codec.id(input.getStockId());
            require(!equivalents.containsKey(input.getStockId()), "精确投入库存不能重复");
            var source = bySource.get(input.getStockId());
            require(source != null && Boolean.TRUE.equals(source.getSourceChecksPassed()), "来源不存在或已知来源检查未通过");
            require(input.getExpectedFingerprint() != null && input.getExpectedFingerprint().matches("[0-9a-f]{64}")
                    && input.getExpectedFingerprint().equals(source.getFingerprint()), "来源完整事实已变化，请重新读取，不改用旧观察量");
            require(policy.getInputUnit().equals(source.getUnit()), "政策投入单位与真实原库存单位不一致");
            require(source.getMaterialCode() != null && !source.getMaterialCode().isBlank(), "原来源物料未明确");
            if (material == null) material = source.getMaterialCode();
            require(material.equals(source.getMaterialCode()), "不同来源物料不能按同一物料当量自动混合，须冻结真实工程转换依据");
            assertInputObject(policy.getInputObjectType(), source);
            BigDecimal available = codec.quantity(source.getQuantity(), false, "真实来源量");
            BigDecimal used = codec.quantity(input.getQuantity(), false, "投入量");
            require(used.compareTo(available) <= 0, "投入量超过该精确来源实际库存");
            require(policy.getPartialInputAllowed() || used.compareTo(available) == 0, "政策不允许部分投入，须使用完整源量");
            if ("SN".equals(policy.getInputObjectType()))
                require(available.compareTo(BigDecimal.ONE) == 0 && used.compareTo(BigDecimal.ONE) == 0, "单件SN须完整1件投入");
            BigDecimal equivalent = used.multiply(factor);
            codec.amount(equivalent);
            if (depanel && !jointOutput) {
                requireWholeSnEquivalent(available.multiply(factor), "拆板完整来源当量");
                requireWholeSnEquivalent(equivalent, "拆板投入当量");
                requireWholeSnEquivalent(available.subtract(used).multiply(factor), "拆板剩余当量");
            }
            equivalents.put(input.getStockId(), equivalent);
            remainders.put(input.getStockId(), codec.amount(available.subtract(used)));
            inputTotal = inputTotal.add(used);
            if (source.getIdentifier() != null && !source.getIdentifier().isBlank())
                sourceIdentifiers.add(source.getIdentifier());
        }
        assertShape(policy.getOperationType(), inputs.size(), outputs.size());

        Map<String, BigDecimal> outputEquivalents = new TreeMap<>();
		List<OutputMeasurement> outputMeasurements = new ArrayList<>();
        Set<String> outputIdentifiers = new HashSet<>();
        Set<String> positions = new HashSet<>(consumedPositions);
        Set<String> missingKeys = new HashSet<>();
        BigDecimal good = BigDecimal.ZERO;
        BigDecimal ng = BigDecimal.ZERO;
        BigDecimal scrap = BigDecimal.ZERO;
        for (var output : outputs) {
            require(output != null, "输出行不能为空");
            codec.code(output.getOutputKey(), "输出键", 100);
            require(!outputEquivalents.containsKey(output.getOutputKey()), "输出键不能重复");
			var specification = outputSpecification(output, policy, jointOutput, specifications);
            String disposition = Objects.toString(output.getDisposition(), "");
            require(Set.of("GOOD", "NG", "SCRAP", "MISSING").contains(disposition), "输出处置未明确");
			require(specification == null || !"INSPECTION".equals(specification.getQualityMode())
					|| !"GOOD".equals(disposition), "需检产出须先登记待判，不能直接判合格");
            boolean missing = "MISSING".equals(disposition);
            BigDecimal quantity = codec.quantity(output.getQuantity(), missing, "输出量");
			// 分配边只使用共同当量。SN 是否完整仍取该规格的实物数量，不按折算量判定。
			BigDecimal equivalent = specification == null ? quantity
					: quantity.multiply(codec.quantity(specification.getEquivalenceFactor(), false, "产出规格当量系数"));
            if (missing) {
                require(depanel && quantity.signum() == 0 && "".equals(output.getIdentifier()), "缺位只能是拆板中的零量空标识，不产生虚假实物");
                missingKeys.add(output.getOutputKey());
            } else {
                codec.code(output.getIdentifier(), "产出实物标识", 100);
                require(outputIdentifiers.add(output.getIdentifier()) && !sourceIdentifiers.contains(output.getIdentifier()),
                        "输出实物标识重复或仍是投入母件标识");
                require(!"SN".equals(output.getObjectType()) || quantity.compareTo(BigDecimal.ONE) == 0, "单件SN输出数量须为1");
                switch (disposition) {
                    case "GOOD" -> good = good.add(equivalent);
                    case "NG" -> ng = ng.add(equivalent);
                    case "SCRAP" -> scrap = scrap.add(equivalent);
                    default -> throw new IllegalStateException("非缺位输出处置未核实");
                }
            }
            if (depanel) {
                codec.code(output.getPositionCode(), "板位", 100);
                require(policy.getPositionCodes().contains(output.getPositionCode()) && positions.add(output.getPositionCode()),
                        "板位已处理、重复或不属于原工程布局");
				require(specification == null || specification.getPositionCodes().contains(output.getPositionCode()),
						"板位与所选工程产出规格不符");
            } else require("".equals(output.getPositionCode()), "非拆板动作不能伪造板位事实");
			outputEquivalents.put(output.getOutputKey(), equivalent);
			if (specification != null) {
				outputMeasurements.add(new OutputMeasurement(output.getOutputKey(), specification.getOutputSpecKey(),
						specification.getRole(), specification.getMaterialCode(), specification.getUnit(),
						output.getObjectType(), disposition, output.getPositionCode(), codec.amount(quantity), codec.amount(equivalent)));
			}
        }
        require(!depanel || policy.getPartialInputAllowed() || positions.size() == policy.getPositionCodes().size(),
                "整拆必须明确全部位置的合格、待判、报废或缺位，不能截断");
        if (depanel) {
            BigDecimal remaining = remainders.values().stream().map(BigDecimal::new).reduce(BigDecimal.ZERO, BigDecimal::add);
            int remainingPositionCount = policy.getPositionCodes().size() - positions.size();
            require(remainingPositionCount == 0 ? remaining.signum() == 0 : remaining.signum() > 0,
                    "板位已全处理时不能仍留母件余量，未选板位也不能在母件已耗尽后悬空");
			BigDecimal positionCapacity = jointOutput ? remainingCapacity(specifications.values(), positions)
					: BigDecimal.valueOf(remainingPositionCount);
			require(remainingPositionCount == 0 || remaining.multiply(factor).compareTo(positionCapacity) <= 0,
					"母件余量当量超过未选板位容量，不能遗漏实物");
        }

        Set<String> edges = new HashSet<>();
        Map<String, BigDecimal> allocatedInputs = new HashMap<>();
        Map<String, BigDecimal> allocatedOutputs = new HashMap<>();
        for (var allocation : plan.getAllocations()) {
            require(allocation != null && equivalents.containsKey(allocation.getStockId())
                            && outputEquivalents.containsKey(allocation.getOutputKey()) && !missingKeys.contains(allocation.getOutputKey()),
                    "分配引用范围外投入/输出或零量缺位");
            require(edges.add(codec.snapshot(List.of(allocation.getStockId(), allocation.getOutputKey()))), "投入到输出的当量边重复");
            BigDecimal quantity = codec.quantity(allocation.getQuantity(), false, "分配当量");
            allocatedInputs.merge(allocation.getStockId(), quantity, BigDecimal::add);
            allocatedOutputs.merge(allocation.getOutputKey(), quantity, BigDecimal::add);
        }
        equivalents.forEach((id, quantity) -> require(quantity.compareTo(allocatedInputs.getOrDefault(id, BigDecimal.ZERO)) == 0,
                "源库存" + id + "投入当量与完整分配不守恒"));
        outputEquivalents.forEach((key, quantity) -> require(quantity.compareTo(allocatedOutputs.getOrDefault(key, BigDecimal.ZERO)) == 0,
                "输出" + key + "当量与全部真实来源分配不守恒"));
        BigDecimal equivalentTotal = equivalents.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        require(equivalentTotal.compareTo(good.add(ng).add(scrap)) == 0,
                "投入与合格、待判、报废的总当量不守恒");

        var result = new MesPhysicalTransformDTO.Calculation();
        result.setOperationType(policy.getOperationType());
        result.setInputUnit(policy.getInputUnit());
        result.setOutputUnit(policy.getOutputUnit());
        result.setInputQuantity(codec.amount(inputTotal));
        result.setInputEquivalent(codec.amount(equivalentTotal));
        result.setGoodQuantity(codec.amount(good));
        if (ng.signum() > 0) {
            result.setNgQuantity(codec.amount(ng));
        }
        result.setScrapQuantity(codec.amount(scrap));
        result.setMissingPositionCount(Integer.toString(missingKeys.size()));
        result.setSourceRemainders(remainders);
        Map<String, String> equivalentTexts = new TreeMap<>();
        equivalents.forEach((id, quantity) -> equivalentTexts.put(id, codec.amount(quantity)));
        result.setSourceEquivalents(equivalentTexts);
        result.setRemainingPositions(policy.getPositionCodes().stream().filter(position -> !positions.contains(position)).toList());
		if (jointOutput) {
			result.setEquivalentUnit(policy.getOutputUnit());
			result.setOutputs(List.copyOf(outputMeasurements));
		}
        return result;
    }

	/** 仅使用预检政策内的唯一规格，旧政策维持同一产出对象。 */
	private OutputSpecification outputSpecification(MesPhysicalTransformDTO.Output output,
			MesPhysicalTransformDTO.Policy policy, boolean jointOutput, Map<String, OutputSpecification> specifications) {
		if (!jointOutput) {
			require(output.getOutputSpecKey() == null && Objects.equals(policy.getOutputObjectType(), output.getObjectType()),
					"输出对象与政策不一致");
			return null;
		}
		String key = codec.code(output.getOutputSpecKey(), "产出规格键", 100);
		var specification = specifications.get(key);
		require(specification != null && Objects.equals(specification.getObjectType(), output.getObjectType()),
				"输出规格不存在或实物对象不属于所选工程规格");
		return specification;
	}

	/** 联产拆板的未选位置均是一个完整 SN，按其专属系数核对剩余容量。 */
	private BigDecimal remainingCapacity(Collection<OutputSpecification> specifications, Set<String> selected) {
		BigDecimal capacity = BigDecimal.ZERO;
		for (var specification : specifications) {
			long remaining = specification.getPositionCodes().stream().filter(position -> !selected.contains(position)).count();
			BigDecimal factor = codec.quantity(specification.getEquivalenceFactor(), false, "产出规格当量系数");
			capacity = capacity.add(factor.multiply(BigDecimal.valueOf(remaining)));
		}
		return capacity;
	}

    /**
     * 每个板位对应完整单件；来源、投入和余量均不能留下分数SN或依赖舍入。
     */
    private void requireWholeSnEquivalent(BigDecimal quantity, String name) {
        codec.amount(quantity);
        require(quantity.stripTrailingZeros().scale() <= 0, name + "必须是整数个SN，不能用分数实物当量拆板");
    }

    private void assertShape(String action, int inputCount, int outputCount) {
        boolean valid = switch (action) {
            case "SPLIT" -> inputCount == 1 && outputCount >= 2;
            case "MERGE" -> inputCount >= 2 && outputCount == 1;
            case "REBATCH" -> inputCount == 1 && outputCount == 1;
            case "DEPANEL" -> inputCount == 1;
            default -> false;
        };
        require(valid, "动作的投入/产出数量结构不正确，不能混用拆分汇合语义");
    }

    private void assertInputObject(String objectType, MesPhysicalTransformDTO.SourceFact source) {
        if (source.getPhysicalObjectType() != null) {
            require(source.getSourceReportId() == null && objectType.equals(source.getPhysicalObjectType())
                            && Set.of("BATCH", "SN", "TRAVELER").contains(source.getPhysicalObjectType())
                            && source.getIdentifier() != null && !source.getIdentifier().isBlank(),
                    "原放行实物的对象类型或标识与目标工程不一致");
            return;
        }
        ReportModeEnum mode;
        try {
            mode = ReportModeEnum.fromCode(source.getReportMode());
        } catch (RuntimeException exception) {
            throw new com.kitex.common.core.exception.CheckedException("原报工对象模式未确认，不能用当前模板反推实物");
        }
        boolean matches = switch (mode) {
            case QUANTITY -> "BATCH".equals(objectType);
            case ONE_CODE -> "SN".equals(objectType);
            case TRANSFER_CARD -> "TRAVELER".equals(objectType) || "PANEL".equals(objectType);
            case PACKAGE_ONE_CODE, PACKAGE_QUANTITY -> false;
        };
        require(matches, "投入对象与原报工不符；包装须沿原拆箱/重组链，不能伪装成普通拆件");
        require(mode == ReportModeEnum.QUANTITY || source.getIdentifier() != null && !source.getIdentifier().isBlank(),
                "原单件/卡标识缺失，不能补造投入身份");
    }
}
