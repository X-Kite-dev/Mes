package com.kitex.mom.mes.service.impl;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mdm.dto.MdmRouteEngineeringDTO;
import com.kitex.mom.mdm.feign.RemoteMdmRouteEngineeringService;
import com.kitex.mom.mes.dto.MesAssemblySlotDTO;
import com.kitex.mom.mes.entity.MesExecutionTemplateEntity;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.mapper.MesExecutionTemplateMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * 编制逐件装配槽位并冻结实际发布工程的紧凑证据；现场不重新读取模板或今日工程。
 */
@Component
@RequiredArgsConstructor
public class MesAssemblySlotEngineering {

	private static final String POLICY = "MES_ASSEMBLY_SLOT_POLICY_V1";
	private static final String FROZEN = "MES_ASSEMBLY_SLOTS_V1";
	private static final int MAX_SLOTS = 50;
	private static final int MAX_POLICY_TEXT = 32000;
	private static final int MAX_SNAPSHOT_TEXT = 4 * 1024 * 1024;
	private static final ObjectMapper JSON = new ObjectMapper()
			.enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
			.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
			.enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

	private final MesActualFactoryAccessService access;
	private final RemoteMdmRouteEngineeringService releases;
	private final MesEngineeringPackageService engineering;
	private final MesExecutionTemplateMapper deployment;

	/**
	 * 按当前已授权工厂与精确节点选发布版本；所选版本的可用BOM行由原工程包计算。
	 * 请求中的组织用于拒绝复用旧页面，不能替代服务端权限。
	 */
	public MesAssemblySlotDTO.Options options(String expectedTenantId, String expectedFactoryCode,
											  String materialCode, String processRouteCode,
											  String routeNodeCode, String processCode, Long selectedId) {
		String factory = access.require("read");
		String tenant = Objects.toString(TenantContextHolder.getTenantId(), "");
		require(!tenant.isBlank() && tenant.equals(expectedTenantId) && factory.equals(expectedFactoryCode),
				"装配工程的组织上下文已变化，请重新打开模板");
		validateScope(materialCode, processRouteCode, routeNodeCode, processCode);
		var candidates = candidates(materialCode, processRouteCode);
		var versions = candidates.stream().map(row -> new MesAssemblySlotDTO.ReleaseOption(
				row.getReleaseId().toString(), row.getVersionNo(), row.getBomId().toString(), row.getBomVersion())).toList();
		List<MesAssemblySlotDTO.LineOption> lines = List.of();
		if (selectedId != null) {
			var candidate = selected(candidates, selectedId);
			var published = engineering.resolve(candidate.getReleaseId(), candidate.getContentHash(), materialCode, factory);
			lines = selectableLines(published, tenant, factory, processRouteCode, routeNodeCode, processCode);
		}
		return new MesAssemblySlotDTO.Options(tenant, factory, ready(), versions, lines);
	}

	/**
	 * 规范化用户仅有权选择的配置键。停用通过空值表达，新派工不会冻结空策略。
	 */
	static String normalize(MesExecutionTemplateEntity template, String identifierAction) {
		String raw = template.getAssemblySlotPolicy();
		if (raw == null || raw.isBlank()) {
			return null;
		}
		validateScope(template.getMaterialCode(), template.getProcessRouteCode(),
				template.getRouteNodeCode(), template.getRouteCode());
		require("ONE_CODE".equals(template.getReportMode())
						&& "CANONICAL_ONLY".equals(template.getIdentifierResolveMode())
						&& "NONE".equals(identifierAction),
				"装配槽位须使用仅规范码的单件报工，并且关闭动态外码转换");
		return json(policy(raw));
	}

	/**
	 * 草稿、发布和切换版本均核真实发布状态、选择范围、BOM行与槽位容量。
	 * 草稿可在执行保护未装齐时配置，发布不允许激活未受保护的报工门。
	 */
	void verify(MesExecutionTemplateEntity template, String factory, boolean publication) {
		if (template.getAssemblySlotPolicy() == null) {
			return;
		}
		require(!publication || ready(), "装配槽位执行保护尚未就绪，请核对当前数据库升级");
		var policy = policy(template.getAssemblySlotPolicy());
		var candidate = selected(candidates(template.getMaterialCode(), template.getProcessRouteCode()),
				positiveId(policy.engineeringReleaseId()));
		require(policy.bomId().equals(candidate.getBomId().toString())
						&& policy.bomVersion().equals(candidate.getBomVersion()),
				"装配槽位绑定的根BOM与已发布工程不一致");
		var selected = engineering.resolve(candidate.getReleaseId(), candidate.getContentHash(),
				template.getMaterialCode(), factory);
		resolve(policy, selected, TenantContextHolder.getTenantId().toString(), factory,
				template.getProcessRouteCode(), template.getRouteNodeCode(), template.getRouteCode());
	}

	/**
	 * 新派工只采用原工单记录的实际发布版本。命中已配置模板但版本不同须显式中止。
	 * 报工使用这里冻结的替代名单，原BOM和节点需求不按当前主数据重采。
	 */
	MesAssemblySlotDTO.Frozen freeze(MesExecutionTemplateEntity template, MesTaskEntity task,
									 MesTaskArrangeEntity arrange) {
		if (template == null || template.getAssemblySlotPolicy() == null) {
			return null;
		}
		require(ready(), "装配槽位执行保护尚未就绪，不能创建此模板的新派工");
		require(!"REWORK".equals(task.getResourceType()) && Objects.equals(task.getCode(), arrange.getTaskCode())
						&& Objects.equals(task.getMatCode(), arrange.getMatCode())
						&& Objects.equals(task.getMatCode(), template.getMaterialCode())
						&& Objects.equals(task.getProcessRouteCode(), template.getProcessRouteCode())
						&& Objects.equals(arrange.getSourceRouteNodeCode(), template.getRouteNodeCode())
						&& Objects.equals(arrange.getRouteCode(), template.getRouteCode()),
				"装配槽位须来自普通生产工单的同一产品及精确执行节点");
		var policy = policy(template.getAssemblySlotPolicy());
		require(policy.engineeringReleaseId().equals(Objects.toString(task.getEngineeringReleaseId(), ""))
						&& policy.bomId().equals(Objects.toString(task.getBomId(), ""))
						&& policy.bomVersion().equals(task.getBomVersion()),
				"本工单的工程版本或BOM与命中的装配模板不一致，请按实际工程选择对应模板");
		var original = engineering.readIssuedOriginal(task);
		require(engineering.sameProjection(task.getBomSnapshot(), original.bomSnapshot()),
				"本工单的装配BOM已偏离原工程发布正文");
		String nodeCode = arrange.getSourceRouteNodeCode();
		String processCode = arrange.getRouteCode();
		var approved = findNode(read(original.routeSnapshot(), MAX_SNAPSHOT_TEXT), nodeCode, processCode);
		var actual = findNode(read(task.getProcessRouteSnapshot(), MAX_SNAPSHOT_TEXT), nodeCode, processCode);
		require(engineering.sameProjection(actual.path("mdmProcessProcedureMatList").toString(),
						approved.path("mdmProcessProcedureMatList").toString()),
				"本派工节点的需求投影已偏离原工程发布正文");
		return resolve(policy, original, task.getTenantId().toString(), task.getFactoryCode(),
				task.getProcessRouteCode(), nodeCode, processCode);
	}

	/**
	 * 从派工原执行快照读真实装配契约。普通和历史派工缺字段保持未启用。
	 */
	static MesAssemblySlotDTO.Frozen readFrozen(MesTaskArrangeEntity arrange) {
		String raw = arrange.getExecutionPolicySnapshot();
		if (raw == null || raw.isBlank()) {
			return null;
		}
		JsonNode result = read(raw, MAX_SNAPSHOT_TEXT).path("assemblySlots");
		if (result.isNull() || result.isMissingNode()) {
			return null;
		}
		fields(result, "version", "engineeringReleaseId", "bomId", "bomVersion", "routeNodeCode", "slots");
		require(FROZEN.equals(text(result.path("version"), 80))
						&& Objects.equals(arrange.getSourceRouteNodeCode(), text(result.path("routeNodeCode"), 64)),
				"装配槽位快照版本或真实稳定节点不一致");
		String bomId = id(result.path("bomId"));
		String releaseId = id(result.path("engineeringReleaseId"));
		String bomVersion = text(result.path("bomVersion"), 100);
		var frozenSlots = result.path("slots");
		require(frozenSlots.isArray() && !frozenSlots.isEmpty() && frozenSlots.size() <= MAX_SLOTS,
				"原装配槽位快照数量无效");
		Set<String> codes = new HashSet<>();
		var slots = new ArrayList<MesAssemblySlotDTO.Slot>();
		boolean hasRequired = false;
		for (JsonNode row : frozenSlots) {
			fields(row, "slotCode", "slotName", "bomLineId", "required", "materialCode", "unit",
					"allowedSubstituteMaterialCodes");
			String code = slotCode(row.path("slotCode"));
			String material = text(row.path("materialCode"), 100);
			boolean required = flag(row.path("required"));
			JsonNode alternates = row.path("allowedSubstituteMaterialCodes");
			require(codes.add(code) && alternates.isArray(), "原装配槽位或许可替代料范围无效");
			var substituteCodes = new TreeSet<String>();
			for (JsonNode alternate : alternates) {
				String alternateCode = text(alternate, 100);
				require(!material.equals(alternateCode) && substituteCodes.add(alternateCode),
						"原装配槽位替代料重复或等于主料");
			}
			slots.add(new MesAssemblySlotDTO.Slot().setSlotCode(code).setSlotName(text(row.path("slotName"), 100))
					.setBomLineId(id(row.path("bomLineId"))).setRequired(required).setMaterialCode(material)
					.setUnit(text(row.path("unit"), 100)).setAllowedSubstituteMaterialCodes(List.copyOf(substituteCodes)));
			hasRequired |= required;
		}
		require(hasRequired, "原装配快照缺少必须安装的槽位");
		return new MesAssemblySlotDTO.Frozen().setVersion(FROZEN).setEngineeringReleaseId(releaseId)
				.setBomId(bomId).setBomVersion(bomVersion).setRouteNodeCode(arrange.getSourceRouteNodeCode())
				.setSlots(List.copyOf(slots));
	}

	/** 检查实际派工是否启用了逐件装配；含正式字段的快照须完整核验。 */
	static boolean configured(MesTaskArrangeEntity arrange) {
		return arrange != null && readFrozen(arrange) != null;
	}

	private boolean ready() {
		return Boolean.TRUE.equals(deployment.assemblySlotFunctionInstalled())
				&& Boolean.TRUE.equals(deployment.assemblySlotReady());
	}

	private List<MdmRouteEngineeringDTO.ProductionCandidate> candidates(String material, String route) {
		var response = releases.productionCandidates(material);
		require(response != null && response.isOk() && response.getData() != null, "读取已发布工程候选失败");
		return response.getData().stream()
				.filter(item -> item != null && material.equals(item.getProductCode()) && route.equals(item.getRouteCode()))
				.filter(item -> item.getReleaseId() != null && item.getReleaseId() > 0 && item.getBomId() != null
						&& item.getBomId() > 0 && item.getBomVersion() != null)
				.toList();
	}

	private MdmRouteEngineeringDTO.ProductionCandidate selected(
			List<MdmRouteEngineeringDTO.ProductionCandidate> rows, long id) {
		var matches = rows.stream().filter(row -> Objects.equals(row.getReleaseId(), id)).toList();
		require(matches.size() == 1, "装配槽位的精确发布工程已退役、不可用或超出本节点范围");
		return matches.get(0);
	}

	private MesAssemblySlotDTO.Frozen resolve(Policy policy, MesEngineeringPackageService.FrozenEngineering source,
											   String tenant, String factory, String route, String node, String process) {
		var byId = new HashMap<String, MesAssemblySlotDTO.LineOption>();
		for (var line : selectableLines(source, tenant, factory, route, node, process)) {
			require(byId.put(line.bomLineId(), line) == null, "已发布BOM的组件行身份重复");
		}
		Map<String, Integer> assigned = new HashMap<>();
		var frozen = new ArrayList<MesAssemblySlotDTO.Slot>(policy.slots().size());
		for (var slot : policy.slots()) {
			var line = byId.get(slot.bomLineId());
			require(line != null, "槽位“" + slot.slotCode() + "”不属于原BOM与本节点唯一的整件投料需求");
			require(assigned.merge(slot.bomLineId(), 1, Integer::sum) <= line.slotCapacity(),
					"组件“" + line.materialCode() + "”的槽位数量超过本节点或BOM的单件容量");
			require(!slot.allowSubstitute() || !line.allowedSubstituteMaterialCodes().isEmpty(),
					"槽位“" + slot.slotCode() + "”未找到当前有效、同单位且一对一的批准替代料");
			frozen.add(new MesAssemblySlotDTO.Slot().setSlotCode(slot.slotCode()).setSlotName(slot.slotName())
					.setBomLineId(line.bomLineId()).setRequired(slot.required()).setMaterialCode(line.materialCode())
					.setUnit(line.unit()).setAllowedSubstituteMaterialCodes(
							slot.allowSubstitute() ? line.allowedSubstituteMaterialCodes() : List.of()));
		}
		return new MesAssemblySlotDTO.Frozen().setVersion(FROZEN)
				.setEngineeringReleaseId(policy.engineeringReleaseId()).setBomId(policy.bomId())
				.setBomVersion(policy.bomVersion()).setRouteNodeCode(node).setSlots(List.copyOf(frozen));
	}

	private List<MesAssemblySlotDTO.LineOption> selectableLines(MesEngineeringPackageService.FrozenEngineering source,
			String tenant, String factory, String route, String nodeCode, String process) {
		var release = source.source();
		require(tenant.equals(release.getTenantId()) && factory.equals(release.getFactoryCode())
						&& route.equals(release.getRouteCode()),
				"装配工程返回范围与实际租户、工厂或路线不一致");
		JsonNode root = read(release.getBundleSnapshot(), MAX_SNAPSHOT_TEXT);
		JsonNode node = findNode(root.path("nodes"), nodeCode, process);
		JsonNode setting = node.path("setting");
		boolean perMaterial = "MATERIAL_CONSUMPTION_V2".equals(setting.path("materialConsumptionSchema").textValue());
		require(perMaterial || setting.path("isBackFlush").isBoolean() && !setting.path("isBackFlush").booleanValue(),
				"原工程节点须明确设置投料，或为组件逐料设置FEED");
		JsonNode materials = node.path("materials");
		JsonNode children = root.path("bomStructure").path("children");
		require(materials.isArray() && children.isArray(), "装配配置缺少同一工程版的完整节点需求或BOM");
		Map<String, List<JsonNode>> requirements = new HashMap<>();
		for (JsonNode row : materials) {
			if (sameScope(row, tenant, factory) && route.equals(row.path("routeCode").asText())
					&& nodeCode.equals(row.path("routeNodeCode").asText()) && process.equals(row.path("processCode").asText())) {
				requirements.computeIfAbsent(row.path("materialCode").asText(), ignored -> new ArrayList<>()).add(row);
			}
		}
		Map<String, Integer> bomOccurrences = new HashMap<>();
		countOccurrences(children, bomOccurrences, 0);
		var result = new ArrayList<MesAssemblySlotDTO.LineOption>();
		LocalDate today = LocalDate.now();
		for (JsonNode line : children) {
			String material = line.path("materialCode").asText();
			String unit = line.path("unit").asText();
			var matching = requirements.get(material);
			if (!sameScope(line, tenant, factory) || !release.getBomId().toString().equals(line.path("bomId").asText())
					|| material.isBlank() || unit.isBlank() || bomOccurrences.getOrDefault(material, 0) != 1
					|| matching == null || matching.size() != 1) {
				continue;
			}
			var demand = matching.get(0);
			int capacity = Math.min(capacity(line.path("quantity")), capacity(demand.path("quantity")));
			if (capacity == 0 || !unit.equals(demand.path("unit").asText())
					|| perMaterial && !"FEED".equals(demand.path("consumptionMode").textValue())) {
				continue;
			}
			String lineId = line.path("id").asText();
			positiveId(lineId);
			result.add(new MesAssemblySlotDTO.LineOption(lineId, material, line.path("materialName").asText(material),
					unit, capacity, substitutes(line, material, unit, today)));
		}
		result.sort(Comparator.comparing(MesAssemblySlotDTO.LineOption::materialCode)
				.thenComparing(MesAssemblySlotDTO.LineOption::bomLineId));
		return withActualSerialMaterial(result, tenant, factory);
	}

	/** 发布工程验证启用状态；实际串码管理与原生单位另按本工厂的物料档核实。 */
	private List<MesAssemblySlotDTO.LineOption> withActualSerialMaterial(List<MesAssemblySlotDTO.LineOption> lines,
																		 String tenant, String factory) {
		Set<String> candidates = new HashSet<>();
		for (var line : lines) {
			candidates.add(line.materialCode());
			candidates.addAll(line.allowedSubstituteMaterialCodes());
		}
		if (candidates.isEmpty()) {
			return List.of();
		}
		Map<String, String> units = new HashMap<>();
		for (var item : deployment.assemblySerialMaterials(positiveId(tenant), factory, candidates)) {
			units.put(item.materialCode(), item.unit());
		}
		return lines.stream().filter(line -> line.unit().equals(units.get(line.materialCode())))
				.map(line -> new MesAssemblySlotDTO.LineOption(line.bomLineId(), line.materialCode(), line.materialName(),
						line.unit(), line.slotCapacity(), line.allowedSubstituteMaterialCodes().stream()
						.filter(code -> line.unit().equals(units.get(code))).toList()))
				.toList();
	}

	private List<String> substitutes(JsonNode line, String material, String unit, LocalDate onDate) {
		String raw = line.path("substitutePolicy").textValue();
		if (raw == null || raw.isBlank()) {
			return List.of();
		}
		JsonNode options = read(raw, MAX_POLICY_TEXT);
		require(options.isArray() && options.size() <= 100, "原BOM批准的替代策略无法完整读取");
		var allowed = new TreeSet<String>();
		for (JsonNode option : options) {
			var ratio = option.path("substituteRatio");
			if (!option.path("enabled").isBoolean() || !option.path("enabled").booleanValue()
					|| !ratio.isNumber() || ratio.decimalValue().compareTo(BigDecimal.ONE) != 0
					|| !unit.equals(option.path("substituteUnit").textValue())
					|| !"STANDARD".equals(option.path("complianceMode").asText("STANDARD"))
					|| restricted(option)
					|| !effective(option.path("effectiveStart"), option.path("effectiveEnd"), onDate)) {
				continue;
			}
			String replacement = text(option.path("substituteCode"), 100);
			require(!replacement.equals(material) && allowed.add(replacement), "原BOM批准的替代料编码重复");
		}
		return List.copyOf(allowed);
	}

	/**
	 * 首版只冻结无额外条件的普通一对一替代。限定合作方、质检或偏离批准的策略仍走对应受控流程。
	 */
	private boolean restricted(JsonNode option) {
		for (String name : List.of("applicableCustomerCodes", "certifiedSupplierCodes", "supplierCertifications",
				"customerApprovals", "allowedQualityResults")) {
			var node = option.path(name);
			if (!node.isMissingNode() && !node.isNull() && (!node.isArray() || !node.isEmpty())) {
				return true;
			}
		}
		return !option.path("supplierCertificateRef").asText("").isBlank()
				|| !option.path("deviationPermitNo").asText("").isBlank()
				|| "TIGHTENED".equals(option.path("inspectionLevel").asText());
	}

	private boolean effective(JsonNode start, JsonNode end, LocalDate day) {
		try {
			LocalDate first = policyDate(start);
			LocalDate last = policyDate(end);
			return (first == null || !day.isBefore(first)) && (last == null || !day.isAfter(last));
		} catch (java.time.DateTimeException failure) {
			throw new CheckedException("原装配候选的替代有效期格式错误，请核对已发布BOM");
		}
	}

	/** MDM原策略曾由Hutool保存日期毫秒；同时接受正式日期文本，不能将未知日期当作没有限制。 */
	private LocalDate policyDate(JsonNode value) {
		if (value.isMissingNode() || value.isNull()) {
			return null;
		}
		if (value.isTextual()) {
			return LocalDate.parse(value.textValue());
		}
		require(value.isIntegralNumber() && value.canConvertToLong(), "原装配候选的替代有效期格式错误，请核对已发布BOM");
		return Instant.ofEpochMilli(value.longValue()).atZone(ZoneId.systemDefault()).toLocalDate();
	}

	private void countOccurrences(JsonNode rows, Map<String, Integer> occurrences, int depth) {
		require(rows.isArray() && depth <= 64, "装配候选的完整BOM层级不可核验");
		for (var row : rows) {
			occurrences.merge(row.path("materialCode").asText(), 1, Integer::sum);
			if (row.path("children").isArray()) {
				countOccurrences(row.path("children"), occurrences, depth + 1);
			}
		}
	}

	private int capacity(JsonNode quantity) {
		if (!quantity.isNumber() || quantity.decimalValue().signum() <= 0
				|| quantity.decimalValue().stripTrailingZeros().scale() > 0) {
			return 0;
		}
		return quantity.decimalValue().min(BigDecimal.valueOf(MAX_SLOTS)).intValueExact();
	}

	private static boolean sameScope(JsonNode row, String tenant, String factory) {
		return tenant.equals(row.path("tenantId").asText()) && factory.equals(row.path("factoryCode").asText());
	}

	private static JsonNode findNode(JsonNode rows, String node, String process) {
		require(rows.isArray(), "已发布工程的节点清单不可核验");
		JsonNode selected = null;
		for (JsonNode row : rows) {
			if (node.equals(row.path("routeNodeCode").asText())) {
				require(selected == null && process.equals(row.path("processCode").asText()),
						"原工程的稳定节点重复或与所选主工序不一致");
				selected = row;
			}
		}
		require(selected != null, "所选稳定节点不在原发布工程内");
		return selected;
	}

	private static void validateScope(String material, String route, String node, String process) {
		require(scopeText(material) && scopeText(route) && scopeText(process)
						&& node != null && node.matches("RN-[1-9][0-9]{0,18}"),
				"逐件装配须先选择适用物料、精确工艺路线及稳定节点");
	}

	private static boolean scopeText(String value) {
		return value != null && !value.isBlank() && value.length() <= 100 && value.equals(value.trim());
	}

	private static Policy policy(String raw) {
		var root = read(raw, MAX_POLICY_TEXT);
		fields(root, "version", "engineeringReleaseId", "bomId", "bomVersion", "slots");
		require(POLICY.equals(text(root.path("version"), 100)), "装配槽位配置版本未知");
		JsonNode source = root.path("slots");
		require(source.isArray() && !source.isEmpty() && source.size() <= MAX_SLOTS,
				"装配配置须有1至50个独立槽位");
		var codes = new HashSet<String>();
		var slots = new ArrayList<Definition>(source.size());
		for (JsonNode row : source) {
			fields(row, "slotCode", "slotName", "bomLineId", "required", "allowSubstitute");
			String code = slotCode(row.path("slotCode"));
			require(codes.add(code), "装配槽位编码“" + code + "”重复");
			slots.add(new Definition(code, text(row.path("slotName"), 100), id(row.path("bomLineId")),
					flag(row.path("required")), flag(row.path("allowSubstitute"))));
		}
		require(slots.stream().anyMatch(Definition::required), "至少配置一个报工前必须安装的槽位");
		return new Policy(POLICY, id(root.path("engineeringReleaseId")), id(root.path("bomId")),
				text(root.path("bomVersion"), 100), List.copyOf(slots));
	}

	private static void fields(JsonNode node, String... expected) {
		Set<String> actual = new HashSet<>();
		node.fieldNames().forEachRemaining(actual::add);
		require(node.isObject() && actual.equals(Set.of(expected)), "装配槽位协议字段缺失、重复或包含未知内容");
	}

	private static boolean flag(JsonNode node) {
		require(node.isBoolean(), "装配槽位必装和替代选项须使用布尔值");
		return node.booleanValue();
	}

	private static String slotCode(JsonNode node) {
		String value = text(node, 50);
		require(value.matches("[A-Z0-9][A-Z0-9_-]{0,49}"), "槽位编码须为大写字母、数字、短横线或下划线");
		return value;
	}

	private static String id(JsonNode node) {
		String value = text(node, 19);
		positiveId(value);
		return value;
	}

	private static long positiveId(String value) {
		require(value != null && value.matches("[1-9][0-9]{0,18}"), "装配工程与BOM身份须为精确Long原号");
		try {
			return Long.parseLong(value);
		} catch (NumberFormatException error) {
			throw new CheckedException("装配工程与BOM身份超过允许范围");
		}
	}

	private static String text(JsonNode node, int limit) {
		String value = node.textValue();
		require(value != null && !value.isBlank() && value.length() <= limit && value.equals(value.strip())
						&& value.codePoints().noneMatch(Character::isISOControl),
				"装配槽位协议包含缺失或者格式不正确的文本");
		return value;
	}

	private static JsonNode read(String raw, int limit) {
		require(raw != null && !raw.isBlank() && raw.length() <= limit, "装配槽位工程正文为空或超过允许容量");
		try {
			return JSON.readTree(raw);
		} catch (Exception failure) {
			throw new CheckedException("装配槽位工程正文格式错误");
		}
	}

	private static String json(Policy value) {
		try {
			return JSON.writeValueAsString(value);
		} catch (Exception failure) {
			throw new CheckedException("装配槽位配置无法完整写入");
		}
	}

	private static void require(boolean condition, String message) {
		if (!condition) {
			throw new CheckedException(message);
		}
	}

	/** 工程编辑只提交版本和明细身份，实际物料、单位和替代权限均由服务端取得。 */
	private record Policy(String version, String engineeringReleaseId, String bomId, String bomVersion,
						  List<Definition> slots) {
	}

	/** 同一真实组件行可按每件容量分配多个稳定位置。 */
	private record Definition(String slotCode, String slotName, String bomLineId, boolean required,
							  boolean allowSubstitute) {
	}
}
