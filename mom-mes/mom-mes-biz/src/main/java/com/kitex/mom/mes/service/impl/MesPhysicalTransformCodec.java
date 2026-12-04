package com.kitex.mom.mes.service.impl;

import cn.hutool.core.bean.BeanUtil;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mdm.support.MdmPhysicalTransformStandardCodec;
import com.kitex.mom.mes.dto.MesPhysicalTransformCommandDTO;
import com.kitex.mom.mes.dto.MesPhysicalTransformDTO;
import com.kitex.mom.mes.dto.MesPhysicalTransformTraceDTO.ReleasedInput;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.temporal.TemporalAccessor;
import java.util.*;

/**
 * 严格转换正文、文本计量和事实指纹；局部JSON配置不改变旧业务的序列化算法。
 */
@Component
public class MesPhysicalTransformCodec {

    public static final String POLICY_VERSION = "MES_PHYSICAL_TRANSFORM_POLICY_V1";
	public static final String POLICY_VERSION_V2 = "MES_PHYSICAL_TRANSFORM_POLICY_V2";
    public static final String SOURCE_VERSION = "MES_PHYSICAL_SOURCE_V1";
    public static final String PREVIEW_VERSION = "MES_PHYSICAL_PREVIEW_V1";
	public static final String PREVIEW_VERSION_V2 = "MES_PHYSICAL_PREVIEW_V2";
    public static final String COMMAND_VERSION = "MES_PHYSICAL_TRANSFORM_COMMAND_V1";
    public static final String COMMAND_VERSION_V2 = "MES_PHYSICAL_TRANSFORM_COMMAND_V2";
	public static final String COMMAND_VERSION_V3 = "MES_PHYSICAL_TRANSFORM_COMMAND_V3";
	/** 放行子库存作为真实投入，目标派工和原放行回执与原命令一同冻结。 */
	public static final String COMMAND_VERSION_V4 = "MES_PHYSICAL_TRANSFORM_COMMAND_V4";
	public static final String RELEASE_SOURCE_VERSION = "MES_PHYSICAL_TRANSFORM_RELEASE_SOURCE_V1";
	private static final String RELEASE_DESCENDANT_VERSION = "MES_TRANSFORM_RELEASE_DESCENDANT_V1";
	private static final int MAX_RELEASE_LEVELS = 32;
    /**
     * 永久原号锁保持旧字面域；升级命令算法不能释放同一tenant/requestId。
     */
    public static final String REQUEST_LOCK_VERSION = COMMAND_VERSION;
    public static final int MAX_SOURCES = 50;
    public static final int MAX_OUTPUTS = 1000;
    public static final int MAX_ALLOCATIONS = 50000;

    private final ObjectMapper json = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    public static void require(boolean condition, String message) {
        if (!condition) throw new CheckedException(message);
    }

    /**
     * 先检查每个JSON字段及类型，禁止Jackson把number转换成字符串或忽略额外字段。
     */
    public MesPhysicalTransformDTO.Plan decode(String rawJson) {
        JsonNode root = tree(rawJson, 16 * 1024 * 1024);
        fields(root, Set.of("expectedTenantId", "expectedFactoryCode", "expectedActorUserId",
                "policyDraft", "inputs", "outputs", "allocations", "reason"));
        texts(root, "expectedTenantId", "expectedFactoryCode", "expectedActorUserId", "policyDraft", "reason");
		var policy = tree(root.path("policyDraft").textValue(), 256 * 1024);
		planItems(root, POLICY_VERSION_V2.equals(policy.path("version").textValue()));
        var result = convert(root, MesPhysicalTransformDTO.Plan.class);
        reason(result.getReason());
        return result;
    }

    /**
     * 严格永久命令与预检分开：没有policyDraft、客户端工艺资格或服务器派工身份。
     */
    public MesPhysicalTransformCommandDTO.Body command(String rawJson) {
        JsonNode root = tree(rawJson, 16 * 1024 * 1024);
        require(root.isObject() && root.path("version").isTextual(), "永久转换版本必须是明确文本字段");
        String version = root.path("version").textValue();
		require(isCommandVersion(version), "永久转换原命令版本未知");
		boolean v3 = COMMAND_VERSION_V3.equals(version);
		boolean v4 = COMMAND_VERSION_V4.equals(version);
		boolean versionedSource = !COMMAND_VERSION.equals(version);
		var permitted = versionedSource ? Set.of("version", "expectedSourceVersion", "expectedTenantId", "expectedFactoryCode", "expectedActorUserId",
                "inputs", "outputs", "allocations", "reason") : Set.of("version", "expectedTenantId", "expectedFactoryCode",
                "expectedActorUserId", "inputs", "outputs", "allocations", "reason");
		if (v4) {
			permitted = new HashSet<>(permitted);
			permitted.addAll(Set.of("targetArrangeId", "qualityReleaseReceiptId", "outputPolicyVersion"));
		}
		fields(root, permitted);
        texts(root, "version", "expectedTenantId", "expectedFactoryCode", "expectedActorUserId", "reason");
        if (versionedSource) {
            texts(root, "expectedSourceVersion");
			String expected = v4 ? RELEASE_SOURCE_VERSION : MesPhysicalTransformSourceFreezeService.SOURCE_VERSION;
            require(expected.equals(root.get("expectedSourceVersion").textValue()), "正式原命令与观察协议版本不一致");
        }
		planItems(root, v3 || v4);
		Class<? extends MesPhysicalTransformCommandDTO.Body> type = switch (version) {
			case COMMAND_VERSION_V4 -> MesPhysicalTransformCommandDTO.BodyV4.class;
			case COMMAND_VERSION_V3 -> MesPhysicalTransformCommandDTO.BodyV3.class;
			case COMMAND_VERSION_V2 -> MesPhysicalTransformCommandDTO.BodyV2.class;
			default -> MesPhysicalTransformCommandDTO.Body.class;
		};
		if (v4) {
			validateReleasedCommand(root);
		}
		var result = convert(root, type);
		if (result instanceof MesPhysicalTransformCommandDTO.BodyV4 released && !usesJointOutputs(released)) {
			// 原传输仍保存空规格文本。同物料计算内部沿用原先的未指定规格语义。
			result.getOutputs().forEach(output -> output.setOutputSpecKey(null));
		}
        id(result.getExpectedTenantId());
        id(result.getExpectedActorUserId());
        code(result.getExpectedFactoryCode(), "观察工厂", 100);
        reason(result.getReason());
        commandItems(result);
        return result;
    }

	/** 旧版永久原号仍可查询、恢复及封存。 */
	public boolean isCommandVersion(String version) {
		return version != null && Set.of(COMMAND_VERSION, COMMAND_VERSION_V2, COMMAND_VERSION_V3, COMMAND_VERSION_V4)
				.contains(version);
	}

	/** 放行来源协议明确独立的目标派工、放行事实及计量版本。 */
	private void validateReleasedCommand(JsonNode root) {
		texts(root, "targetArrangeId", "qualityReleaseReceiptId", "outputPolicyVersion");
		id(root.path("targetArrangeId").textValue());
		id(root.path("qualityReleaseReceiptId").textValue());
		String policy = root.path("outputPolicyVersion").textValue();
		require(Set.of(POLICY_VERSION, POLICY_VERSION_V2).contains(policy), "放行再次转换缺明确工程计量版本");
		require(root.path("inputs").size() == 1, "请一次选择一条完整放行子库存");
		for (JsonNode output : root.path("outputs")) {
			require(output.path("positionCode").textValue().isEmpty() && !"MISSING".equals(output.path("disposition").textValue()),
					"放行实物转换沿实际库存对象，不能登记未经采集的板位或缺位");
			if (POLICY_VERSION.equals(policy)) {
				require(output.path("outputSpecKey").textValue().isEmpty(), "同物料政策没有联产规格");
			}
		}
	}

	/** 执行、冻结和原号回执使用相同计量版本判定。 */
	public boolean usesJointOutputs(MesPhysicalTransformCommandDTO.Body body) {
		return body instanceof MesPhysicalTransformCommandDTO.BodyV3
				|| body instanceof MesPhysicalTransformCommandDTO.BodyV4 released
						&& POLICY_VERSION_V2.equals(released.getOutputPolicyVersion());
	}

    /**
     * 原号封存请求也是严格文本协议，避免DTO读取时number到字符串的隐式转换。
     */
    public MesPhysicalTransformCommandDTO.Seal seal(String rawJson) {
        JsonNode root = tree(rawJson, 16 * 1024);
        fields(root, Set.of("expectedFingerprint", "reason"));
        texts(root, "expectedFingerprint", "reason");
        var result = convert(root, MesPhysicalTransformCommandDTO.Seal.class);
        require(result.getExpectedFingerprint().matches("[0-9a-f]{64}"), "封存原正文指纹必须为SHA-256文本");
        reason(result.getReason());
        return result;
    }

    /**
     * 两种协议共用字段形状检查，但不混用政策草案与正式命令权限。
     */
    private void planItems(JsonNode root, boolean jointOutput) {
        array(root, "inputs", 1, MAX_SOURCES);
        array(root, "outputs", 1, MAX_OUTPUTS);
        array(root, "allocations", 1, MAX_ALLOCATIONS);
        for (JsonNode input : root.get("inputs")) {
            fields(input, Set.of("stockId", "expectedFingerprint", "quantity"));
            texts(input, "stockId", "expectedFingerprint", "quantity");
        }
		for (JsonNode output : root.get("outputs")) {
			Set<String> outputFields = jointOutput
					? Set.of("outputKey", "identifier", "objectType", "quantity", "disposition", "positionCode", "outputSpecKey")
					: Set.of("outputKey", "identifier", "objectType", "quantity", "disposition", "positionCode");
			fields(output, outputFields);
			texts(output, "outputKey", "identifier", "objectType", "quantity", "disposition", "positionCode");
			if (jointOutput) {
				texts(output, "outputSpecKey");
			}
		}
        for (JsonNode edge : root.get("allocations")) {
            fields(edge, Set.of("stockId", "outputKey", "quantity"));
            texts(edge, "stockId", "outputKey", "quantity");
        }
    }

    /**
     * 登记阶段仅核传输完整性及输出分配；投入当量/工艺/原事实须后续锁内再核。
     */
    private void commandItems(MesPhysicalTransformCommandDTO.Body body) {
		boolean jointOutput = usesJointOutputs(body);
		boolean jointDepanel = isJointDepanel(body);
		require(!jointOutput || body.getInputs().size() == 1 && (jointDepanel || body.getOutputs().size() >= 2),
				"联产须有一条实际投入，拆分时须有至少两条产出");
        Set<String> inputIds = new HashSet<>();
        for (var input : body.getInputs()) {
            id(input.getStockId());
            require(inputIds.add(input.getStockId()), "精确投入库存不能重复");
            require(input.getExpectedFingerprint().matches("[0-9a-f]{64}"), "每源完整观察指纹必须为SHA-256文本");
            quantity(input.getQuantity(), false, "投入量");
        }
        Map<String, BigDecimal> outputQuantities = new HashMap<>();
        Set<String> identifiers = new HashSet<>();
        Set<String> positions = new HashSet<>();
        Set<String> missing = new HashSet<>();
        for (var output : body.getOutputs()) {
            code(output.getOutputKey(), "输出键", 100);
            require(!outputQuantities.containsKey(output.getOutputKey()), "输出键不能重复");
            require(Set.of("BATCH", "SN", "TRAVELER").contains(output.getObjectType()), "产出对象未知");
            require(Set.of("GOOD", "NG", "SCRAP", "MISSING").contains(output.getDisposition()), "产出处置未知");
            boolean absent = "MISSING".equals(output.getDisposition());
            BigDecimal amount = quantity(output.getQuantity(), absent, "产出量");
			if (jointOutput) {
				code(output.getOutputSpecKey(), "产出规格键", 100);
				require(jointDepanel
								? !output.getPositionCode().isEmpty() && "SN".equals(output.getObjectType())
								: !absent && output.getPositionCode().isEmpty(),
						"联产拆板须逐行指定 SN 板位，联产拆分使用无板位的实物");
			}
            if (absent) {
                require(amount.signum() == 0 && output.getIdentifier().isEmpty() && "SN".equals(output.getObjectType()),
                        "缺位须零量/空标识/SN位置，不产生实物");
                missing.add(output.getOutputKey());
            } else {
                code(output.getIdentifier(), "产出标识", 100);
                require(identifiers.add(output.getIdentifier()), "产出标识不能重复");
                require(!"SN".equals(output.getObjectType()) || amount.compareTo(BigDecimal.ONE) == 0, "单件SN必须完整1件");
            }
            if (!output.getPositionCode().isEmpty()) {
                code(output.getPositionCode(), "位置编码", 100);
                require(positions.add(output.getPositionCode()), "位置编码不能重复");
            }
            require(!absent || !output.getPositionCode().isEmpty(), "缺位须指定原位置，不是假空产出");
            outputQuantities.put(output.getOutputKey(), amount);
        }
        Set<String> edges = new HashSet<>();
        Set<String> allocatedInputs = new HashSet<>();
        Map<String, BigDecimal> allocatedOutputs = new HashMap<>();
        for (var edge : body.getAllocations()) {
            require(inputIds.contains(edge.getStockId()) && outputQuantities.containsKey(edge.getOutputKey())
                    && !missing.contains(edge.getOutputKey()), "分配引用范围外来源/产出或缺位");
            require(edges.add(snapshot(List.of(edge.getStockId(), edge.getOutputKey()))), "每源到每产出的分配边不能重复");
            BigDecimal amount = quantity(edge.getQuantity(), false, "分配当量");
            allocatedInputs.add(edge.getStockId());
            allocatedOutputs.merge(edge.getOutputKey(), amount, BigDecimal::add);
        }
        require(allocatedInputs.equals(inputIds), "每一来源必须有分配，不能漏源");
		// 登记只证明原命令完整。V3 实物量不能直接与当量比较，待原派工工程锁内计算。
		if (jointOutput) {
			var produced = new HashSet<>(outputQuantities.keySet());
			produced.removeAll(missing);
			require(allocatedOutputs.keySet().equals(produced), "联产各实际输出须有完整正量分配");
		} else {
			outputQuantities.forEach((key, amount) -> require(amount.compareTo(
					allocatedOutputs.getOrDefault(key, BigDecimal.ZERO)) == 0, "产出" + key + "的全部来源分配不完整"));
		}
    }

    /**
     * 只返回数学政策草案；不证明工程发布、单位资格或现场工艺版本。
     */
    public MesPhysicalTransformDTO.Policy policy(String rawJson) {
        JsonNode root = tree(rawJson, 256 * 1024);
        fields(root, Set.of("version", "operationType", "inputObjectType", "outputObjectType", "inputUnit",
                "outputUnit", "equivalenceFactor", "partialInputAllowed", "positionCodes"));
        texts(root, "version", "operationType", "inputObjectType", "outputObjectType", "inputUnit", "outputUnit",
                "equivalenceFactor");
        require(root.get("partialInputAllowed").isBoolean(), "partialInputAllowed必须是boolean");
        array(root, "positionCodes", 0, MAX_OUTPUTS);
        for (JsonNode position : root.get("positionCodes")) {
            require(position.isTextual(), "位置编码必须为文本");
            code(position.textValue(), "位置编码", 100);
        }
        var result = convert(root, MesPhysicalTransformDTO.Policy.class);
        require(POLICY_VERSION.equals(result.getVersion()), "不支持的实物转换政策版本");
        require(Set.of("SPLIT", "MERGE", "REBATCH", "DEPANEL").contains(result.getOperationType()), "不支持的转换动作");
        require(Set.of("BATCH", "SN", "TRAVELER", "PANEL").contains(result.getInputObjectType()), "不支持的投入对象");
        require(Set.of("BATCH", "SN", "TRAVELER").contains(result.getOutputObjectType()), "不支持的产出对象");
        code(result.getInputUnit(), "投入单位", 100);
        code(result.getOutputUnit(), "当量单位", 100);
        BigDecimal factor = quantity(result.getEquivalenceFactor(), false, "当量系数");
        require(!result.getInputUnit().equals(result.getOutputUnit()) || factor.compareTo(BigDecimal.ONE) == 0,
                "同一单位的当量系数只能为1，不能用系数增加同单位产量");
        require(result.getPositionCodes().stream().distinct().count() == result.getPositionCodes().size(), "政策位置不能重复");
        boolean depanel = "DEPANEL".equals(result.getOperationType());
        require(depanel == !result.getPositionCodes().isEmpty(), "仅拆板动作必须声明完整非空位置集合");
        require(!depanel || "PANEL".equals(result.getInputObjectType()) && "SN".equals(result.getOutputObjectType()),
                "拆板必须是PANEL投入至逐SN输出");
        require(depanel || !"PANEL".equals(result.getInputObjectType()), "PANEL对象须使用明确位置拆板动作");
        require(!"SN".equals(result.getInputObjectType()) || !result.getPartialInputAllowed(), "SN不能允许部分投入");
        require(!depanel || !result.getPartialInputAllowed() || factor.compareTo(BigDecimal.ONE) == 0,
                "部分拆板必须沿同单位位置数量，不能用分数面板代替真实剩余位置");
        return result;
    }

	/**
	 * 读取同一工程定义的联产计量结构。调用方另行验证其来自草案或实际冻结派工。
	 * @param rawJson 原数学政策草案正文
	 * @return 按政策版本校验的计算合同，跨单位记录身份仍由工程实际核验
	 */
	public MesPhysicalTransformDTO.Policy previewPolicy(String rawJson) {
		JsonNode draft = tree(rawJson, 256 * 1024);
		if (!POLICY_VERSION_V2.equals(draft.path("version").textValue())) {
			return policy(rawJson);
		}
		String normalized = MdmPhysicalTransformStandardCodec.policy(rawJson);
		return convert(tree(normalized, 256 * 1024), MesPhysicalTransformDTO.Policy.class);
	}

	/** 从 V3 严格命令的逐位结构识别拆板。实际动作还须与锁内原派工政策完全一致。 */
	public boolean isJointDepanel(MesPhysicalTransformCommandDTO.Body body) {
		return body instanceof MesPhysicalTransformCommandDTO.BodyV3
				&& body.getOutputs().stream().anyMatch(output -> !output.getPositionCode().isEmpty());
	}

	/** 正式联产沿冻结派工核对动作，不能将逐位拆板命令按普通拆分受理。 */
	public MesPhysicalTransformDTO.Policy commandPolicy(MesPhysicalTransformCommandDTO.BodyV2 body, String configuration) {
		if (body instanceof MesPhysicalTransformCommandDTO.BodyV4 released) {
			var frozen = previewPolicy(configuration);
			require(released.getOutputPolicyVersion().equals(frozen.getVersion()), "放行实物计量版本与所选派工冻结工程不一致");
			require(Set.of("SPLIT", "REBATCH").contains(frozen.getOperationType()), "目标派工须冻结拆分或转批工程");
			return frozen;
		}
		if (!(body instanceof MesPhysicalTransformCommandDTO.BodyV3)) {
			return policy(configuration);
		}
		var policy = previewPolicy(configuration);
		String operation = isJointDepanel(body) ? "DEPANEL" : "SPLIT";
		require(POLICY_VERSION_V2.equals(policy.getVersion()) && operation.equals(policy.getOperationType()),
				"正式联产命令动作须与原派工冻结的联产工程一致");
		return policy;
	}

    /**
     * 精确正Long文本，拒绝前导零、超界与浮点转换。
     */
    public Long id(String value) {
        require(value != null && value.matches("[1-9][0-9]{0,18}"), "库存及实名ID须为精确正整数文本");
        try {
            return Long.valueOf(value);
        } catch (NumberFormatException exception) {
            throw new CheckedException("ID超出Long范围，不得截断");
        }
    }

    /**
     * 28位有效数字、8位小数，不支持指数/符号/空白和隐式舍入。
     */
    public BigDecimal quantity(String value, boolean allowZero, String label) {
        require(value != null && value.length() <= 40 && value.matches("(0|[1-9][0-9]*)(\\.[0-9]+)?"),
                label + "须为无指数和符号的精确小数文本");
        BigDecimal result = new BigDecimal(value);
        require(result.precision() <= 28 && result.scale() <= 8 && (allowZero ? result.signum() >= 0 : result.signum() > 0),
                label + "须满足28位有效数字/8位小数及有效正量规则");
        return result;
    }

    /** 共同当量由实物量与冻结系数相乘得到，最多保留两者合计的16位小数。 */
    public BigDecimal derivedEquivalent(String value, String label) {
        require(value != null && value.matches("(0|[1-9][0-9]{0,27})(\\.[0-9]{1,16})?"),
                label + "须为精确十进制文本，最多28位整数、16位小数");
        BigDecimal result = new BigDecimal(value);
        require(result.signum() > 0, label + "须大于零");
        return result;
    }

    /**
     * 计算结果必须仍精确可表示，不能将超精度当量四舍五入。
     */
    public String amount(BigDecimal value) {
        BigDecimal normalized = value.stripTrailingZeros();
        require(value.signum() >= 0 && normalized.scale() <= 8
                && normalized.precision() + Math.max(0, -normalized.scale()) <= 28, "计算当量超出28位/8位精度，禁止舍入");
        return normalized.toPlainString();
    }

    /**
     * 标识/单位/键保持原文；首尾空白与Web/PG使用同一显式字符集，不依赖strip/trim差异。
     */
    public String code(String value, String label, int maxLength) {
        require(value != null && !value.isEmpty() && value.length() <= maxLength
                && !boundaryWhitespace(value.charAt(0)) && !boundaryWhitespace(value.charAt(value.length() - 1))
                && value.codePoints().noneMatch(Character::isISOControl), label + "为空、过长、含控制字符或首尾空白");
        return value;
    }

    /**
     * C0/C1另行全串拒绝；此集覆盖合法Unicode空白及BOM，三层协议保持一致。
     */
    private boolean boundaryWhitespace(char value) {
        return value == '\u0020' || value == '\u00a0' || value == '\u1680'
                || (value >= '\u2000' && value <= '\u200a') || value == '\u2028' || value == '\u2029'
                || value == '\u202f' || value == '\u205f' || value == '\u3000' || value == '\ufeff';
    }

    /**
     * 原因完整保留；非法字符在任何落账之前拒绝。
     */
    public void reason(String value) {
        require(value != null && !value.isBlank() && value.length() <= 1000
                && value.codePoints().noneMatch(Character::isISOControl), "转换原因须为1至1000字且不含控制字符");
    }

    /**
     * 明确版本字段集内数字/时间/boolean为文本；实体增长不能偷偷扩旧V1，缺字段也拒绝。
     */
    public Map<String, String> facts(Object bean) {
        Map<String, String> result = new TreeMap<>();
        if (bean == null) return result;
        var expected = MesPhysicalTransformFactSchema.fields(bean.getClass());
        var values = BeanUtil.beanToMap(bean);
        require(values.keySet().containsAll(expected), "实体缺少原来源算法的明确字段，不能缩减旧事实");
        expected.forEach(key -> {
            Object value = values.get(key);
            if (value == null) result.put(key, null);
            else if (value instanceof BigDecimal number) result.put(key, number.toPlainString());
            else if (value instanceof String || value instanceof Number || value instanceof Boolean
                    || value instanceof TemporalAccessor || value instanceof Enum<?>) result.put(key, value.toString());
            else throw new CheckedException("来源事实字段" + key + "不是可冻结标量，禁止截断");
        });
        return result;
    }

    /**
     * 固定局部JSON写法；事实Map以TreeMap顺序提供，不依赖全局Jackson配置。
     */
    public String snapshot(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception exception) {
            throw new CheckedException("实物转换证据无法完整序列化");
        }
    }

    /**
     * 带域版本前缀的UTF-8 SHA-256，不复用旧报工或SOP指纹语义。
     */
    public String fingerprint(String version, String snapshot) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((version + "|" + snapshot).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("JDK不提供SHA-256", exception);
        }
    }

    private JsonNode tree(String source, int maxLength) {
        require(source != null && !source.isBlank() && source.length() <= maxLength, "转换JSON为空或超过完整文档限制");
        try {
            return json.readTree(source);
        } catch (Exception exception) {
            throw new CheckedException("转换JSON格式非法、字段重复或存在尾随内容");
        }
    }

    /**
     * 原冻结契约使用同一局部严格JSON读取，保留长整数，拒绝重复键及尾随内容。
     */
    public JsonNode objectDocument(String source, int maxLength) {
        JsonNode result = tree(source, maxLength);
        require(result != null && result.isObject(), "原转换配置/契约必须是完整JSON对象");
        return result;
    }

	/**
	 * 读取真实放行原件里的上一层投入。
	 *
	 * @param origin 同厂库存的冻结放行原件
	 * @return 仅多代转换包含上一级放行投入
	 */
	public ReleasedInput releasedParent(JsonNode origin) {
		JsonNode parent = origin.get("releasedInput");
		JsonNode version = origin.get("lineageVersion");
		if (parent == null && version == null) {
			return null;
		}
		require(version != null && RELEASE_DESCENDANT_VERSION.equals(version.textValue())
				&& parent != null && parent.isObject(), "再次转换冻结原件缺上一层放行或协议不完整");
		return convert(parent, ReleasedInput.class);
	}

	/**
	 * 对照各层自己的放行量和分配边，检查实际投入关联、报工身份和循环。
	 *
	 * @param released 当前转换直接使用的放行链
	 */
	public void verifyReleasedAncestry(ReleasedInput released) {
		var releases = new HashSet<String>();
		var executions = new HashSet<String>();
		var stocks = new HashSet<String>();
		int level = 0;
		for (ReleasedInput input = released; input != null; input = input.parent()) {
			ReleasedInput parent = input.parent();
			require(++level <= MAX_RELEASE_LEVELS && releases.add(input.qualityReleaseReceiptId())
					&& executions.add(input.sourceExecutionId()), "多层放行来源超过深度或存在重复");
			id(input.qualityOriginCaseId());
			id(input.qualityReleaseReceiptId());
			id(input.sourceBirthFlowId());
			id(input.sourceExecutionId());
			id(input.sourceOutputId());
			id(input.sourceOutputStockId());
			if (level > 1 || parent != null || input.sourceStockId() != null) {
				id(input.sourceStockId());
				require(stocks.add(input.sourceStockId()) && !input.sourceStockId().equals(input.sourceOutputStockId()),
						"多层放行投入库存重复或指向原隔离库存");
			}
			code(input.unit(), "原放行实物单位", 100);
			quantity(input.quantity(), false, "原放行实物量");
			code(input.equivalentUnit(), "原放行共同当量单位", 100);
			BigDecimal expected = derivedEquivalent(input.equivalentQuantity(), "原放行共同当量");
			var shares = input.shares();
			require(shares != null && !shares.isEmpty() && shares.size() <= MAX_SOURCES
					&& (parent == null || shares.size() == 1), "放行来源缺对应的实际分配");
			var allocations = new HashSet<String>();
			BigDecimal total = BigDecimal.ZERO;
			for (var share : shares) {
				require(share != null && allocations.add(share.allocationId()), "上游放行分配缺失或重复");
				id(share.allocationId());
				id(share.sourceStockId());
				id(share.outFlowId());
				code(share.sourceUnit(), "上游投入库存单位", 100);
				if (parent == null) {
					id(share.sourceReportId());
				} else {
					require(share.sourceReportId() == null && share.sourceStockId().equals(parent.sourceStockId())
							&& share.sourceUnit().equals(parent.unit()) && !share.outFlowId().equals(parent.sourceBirthFlowId()),
							"多层转换的直接投入与上一层放行库存或扣料流水不一致");
				}
				total = total.add(derivedEquivalent(share.equivalentQuantity(), "本层放行分配当量"));
			}
			require(total.compareTo(expected) == 0, "上游放行分配与本层原共同当量不一致");
		}
	}

    private void fields(JsonNode value, Set<String> expected) {
        require(value != null && value.isObject() && value.size() == expected.size(), "转换正文缺字段或包含未声明字段");
        expected.forEach(field -> require(value.has(field), "转换正文缺少字段" + field));
    }

    private void texts(JsonNode value, String... fields) {
        for (String field : fields)
            require(value.get(field).isTextual(), field + "必须为文本，不接number/boolean/null强转");
    }

    private void array(JsonNode value, String field, int min, int max) {
        JsonNode array = value.get(field);
        require(array.isArray() && array.size() >= min && array.size() <= max, field + "集合数量须为" + min + "至" + max);
    }

    private <T> T convert(JsonNode value, Class<T> type) {
        try {
            return json.treeToValue(value, type);
        } catch (Exception exception) {
            throw new CheckedException("转换正文类型不符合严格协议");
        }
    }
}
