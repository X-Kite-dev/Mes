package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.kitex.mom.mdm.enums.MaterialInboundAllocationMode;
import com.kitex.mom.mdm.feign.RemoteMaterialService;
import com.kitex.mom.mes.dto.MesFurnaceBatchDTO.Dispatch;
import com.kitex.mom.mes.dto.MesFurnaceBatchDTO.Parameter;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.entity.MesTravelerEntity;
import com.kitex.mom.mes.enums.MesDeviceGateStageEnum;
import com.kitex.mom.mes.enums.MesReportChannelEnum;
import com.kitex.mom.mes.enums.ReportModeEnum;
import com.kitex.mom.mes.enums.WorksiteTypeEnum;
import com.kitex.mom.mes.mapper.MesFurnaceBatchStore.Scope;
import com.kitex.mom.mes.mapper.MesFurnaceBatchStore.Site;
import com.kitex.mom.mes.mapper.MesTaskArrangeMapper;
import com.kitex.mom.mes.mapper.MesTaskMapper;
import com.kitex.mom.mes.mapper.MesTaskReportMapper;
import com.kitex.mom.mes.mapper.MesTravelerMapper;
import com.kitex.mom.mes.service.MesChangePointHandleService;
import com.kitex.mom.mes.service.MesDeviceGateService;
import com.kitex.mom.mes.service.MesExecutionTemplateService;
import com.kitex.mom.mes.util.MesFrozenExecutionGraph;
import com.kitex.mom.mes.util.MesPredecessorPassEvidence;
import com.kitex.mom.mes.util.MesWorksiteTriggerProjection;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/** 炉批的真实派工、冻结标准和物理标识来源校验。不得按手填前序或当前标准补造旧工单依据。 */
@Component
@RequiredArgsConstructor
class MesFurnaceBasis {

	private static final Set<ReportModeEnum> MODES = Set.of(ReportModeEnum.ONE_CODE, ReportModeEnum.TRANSFER_CARD);

	private final MesTaskArrangeMapper arrangements;
	private final MesTaskMapper tasks;
	private final MesTaskReportMapper reports;
	private final MesTravelerMapper travelers;
	private final MesExecutionTaskLock taskLock;
	private final MesExecutionNodeReader nodes;
	private final MesReportNodeGate nodeGate;
	private final MesTravelerQuantityService travelerQuantities;
	private final MesEngineeringPackageService engineering;
	private final MesExecutionTemplateService templates;
	private final RemoteMaterialService materials;
	private final MesDeviceGateService deviceGate;
	private final MesChangePointHandleService changePoints;
	private final MesAndonProductionReleaseService andon;
	private final MesRepairProductionReleaseService repair;
	private final MesTerminalExecutionGuard terminal;
	private final MesPhysicalTransformCodec codec;

	/** 读取当前实际组织的派工。必要的写入验证须在稳定工单锁之后锁行。 */
	MesTaskArrangeEntity dispatch(Scope org, long id, boolean lock) {
		var owner = lock ? taskLock.arrange(id) : null;
		var row = selectDispatch(org, id, lock);
		require(row != null, "当前工厂未找到原派工");
		if (lock) {
			taskLock.assertArrange(owner, row);
		}
		return row;
	}

	/** 入口探测只查询当前组织的原派工，未查到时没有操作或历史入口。 */
	MesTaskArrangeEntity findDispatch(Scope org, long id) {
		return selectDispatch(org, id, false);
	}

	private MesTaskArrangeEntity selectDispatch(Scope org, long id, boolean lock) {
		var query = arrangements(org).eq(MesTaskArrangeEntity::getId, id);
		if (lock) {
			query.last("FOR UPDATE");
		}
		return arrangements.selectOne(query);
	}

	/** 原工位选择只展示实际同设备、同节点且归本人作业的开工派工候选。 */
	List<Dispatch> candidates(Scope org, MesTaskArrangeEntity anchor, Site site, String actor) {
		var rows = arrangements.selectList(arrangements(org)
				.eq(MesTaskArrangeEntity::getPlannedDeviceCode, anchor.getPlannedDeviceCode())
				.eq(MesTaskArrangeEntity::getActualWorksiteCode, anchor.getActualWorksiteCode())
				.eq(MesTaskArrangeEntity::getRouteCode, anchor.getRouteCode())
				.eq(MesTaskArrangeEntity::getSourceRouteNodeCode, anchor.getSourceRouteNodeCode())
				.eq(MesTaskArrangeEntity::getStatus, "PRODUCT")
				.orderByDesc(MesTaskArrangeEntity::getId).last("LIMIT 100")).stream()
				.filter(row -> supports(row) && assigned(row, actor)).toList();
		if (rows.isEmpty()) {
			return List.of();
		}
		var taskCodes = rows.stream().map(MesTaskArrangeEntity::getTaskCode).distinct().toList();
		var owners = tasks.selectList(new LambdaQueryWrapper<MesTaskEntity>()
				.eq(MesTaskEntity::getTenantId, org.tenant())
				.eq(MesTaskEntity::getFactoryCode, org.factory())
				.in(MesTaskEntity::getCode, taskCodes)).stream()
				.collect(Collectors.groupingBy(MesTaskEntity::getCode));
		return rows.stream()
				.filter(row -> {
					var matches = owners.getOrDefault(row.getTaskCode(), List.of());
					return matches.size() == 1 && Objects.equals(matches.get(0).getProcessRouteId(), site.route())
							&& Objects.equals(matches.get(0).getMatCode(), row.getMatCode());
				})
				.map(row -> view(row, site.route()))
				.toList();
	}

	/** 普通非炉批派工可继续查看历史，创建操作需真实稳定节点及允许的物理标识模式。 */
	boolean supports(MesTaskArrangeEntity arrange) {
		ReportModeEnum currentMode = mode(arrange);
		return currentMode != null && MODES.contains(currentMode)
				&& MesFrozenExecutionGraph.NODE_EXECUTION_V1.equals(arrange.getRouteExecutionSchemaVersion())
				&& !StrUtil.hasBlank(arrange.getSourceRouteNodeCode(), arrange.getActualWorksiteCode(), arrange.getPlannedDeviceCode());
	}

	/** 原派工记录的实际作业员才可装载或为来源成员报工。 */
	boolean assigned(MesTaskArrangeEntity arrange, String actor) {
		return StrUtil.isNotBlank(actor) && StrUtil.isNotBlank(arrange.getWorkerCode())
				&& StrUtil.splitTrim(arrange.getWorkerCode(), ',').contains(actor);
	}

	/** 真实工艺父路线及实际站点，是该设备上发布规则和创建炉批的匹配身份。 */
	Site site(Scope org, MesTaskArrangeEntity arrange) {
		var site = site(arrange, task(org, arrange));
		require(site != null, "炉批需要实际工位设备、原路线稳定节点和单件码或流转卡派工");
		return site;
	}

	/** 使用原作业一致的工单和路线匹配条件，缺失或不唯一时只保留可核验的历史入口。 */
	Site entrySite(Scope org, MesTaskArrangeEntity arrange) {
		if (!supports(arrange) || StrUtil.hasBlank(arrange.getTaskCode(), arrange.getMatCode())) {
			return null;
		}
		return site(arrange, findTask(org, arrange));
	}

	private Site site(MesTaskArrangeEntity arrange, MesTaskEntity task) {
		if (!supports(arrange) || task == null || task.getProcessRouteId() == null || task.getProcessRouteId() <= 0) {
			return null;
		}
		return new Site(task.getProcessRouteId(), arrange.getSourceRouteNodeCode(),
				arrange.getPlannedDeviceCode(), arrange.getActualWorksiteCode());
	}

	/** 精确 ID 及实际资源用于作业端选单与原记录冻结。 */
	Dispatch view(MesTaskArrangeEntity arrange, Long routeId) {
		ReportModeEnum mode = mode(arrange);
		return new Dispatch(arrange.getId().toString(), arrange.getCode(), arrange.getTaskCode(), arrange.getMatCode(),
				arrange.getPlannedDeviceCode(), arrange.getActualWorksiteCode(),
				routeId == null ? null : routeId.toString(), arrange.getSourceRouteNodeCode(),
				mode == null ? null : mode.getCode());
	}

	/**
	 * 目标派工适用的冻结规则。运行门在开炉和复工时重核，结果记录仍允许现场记载异常。
	 *
	 * @param operational 是否需经过实际设备、维修、安灯和变化点开工条件
	 */
	Standard standard(Scope org, MesTaskArrangeEntity arrange, MesReportChannelEnum channel,
			boolean operational) {
		require(supports(arrange), "当前派工未冻结可用于炉批的实际标识、工位和节点");
		MesTaskEntity task = task(org, arrange);
		require(!"REWORK".equals(task.getResourceType()) && task.getProcessRouteId() != null
				&& MesBatchInboundAllocation.mode(task) == MaterialInboundAllocationMode.WHOLE_IN_ORDER,
				"炉批当前需要正常生产、可按整件核量的实际工单");
		var context = nodes.read(arrange);
		MesReportParentStateGuard.validate(arrange, task, context.current(), false);
		require(arrange.getStartTime() != null && !context.predecessors().isEmpty(),
				"炉批装载需要已开工派工和具备实物原报工的直接前序");
		require(MesWorksiteTriggerProjection.forExecution(context.current(), arrange) == WorksiteTypeEnum.MANUAL,
				"炉批成员由现场确认实际装卸，原工位须开放人工报工");
		var contract = templates.contract(arrange);
		boolean allowChannel = channel == MesReportChannelEnum.MOBILE
				? Boolean.TRUE.equals(contract.getMobileAllowed()) : Boolean.TRUE.equals(contract.getStationAllowed());
		require(allowChannel && contract.getAllowedTriggers().contains("MANUAL")
				&& "NONE".equals(contract.getIdentifierNodePolicy().getAction()), "原执行模板未开放此终端的普通扫码报工");
		terminal.assertUnoccupied(arrange);
		if (operational) {
			changePoints.assertReportAllowed(arrange);
			andon.assertAllowed(arrange, "炉批开炉或复工");
			repair.assertAllowed(arrange, "炉批开炉或复工");
			var decision = deviceGate.check(MesDeviceGateStageEnum.REPORT, arrange, arrange.getPlannedDeviceCode(),
					arrange.getActualWorksiteCode());
			require(Boolean.TRUE.equals(decision.getAllowed()), "炉批设备门阻断：" + decision.getMessage());
		}
		engineering.readIssuedOriginal(task);
		String raw = context.current().getProcessParameterStandardSnapshot();
		require(raw != null && MesProcessParameterStandardFreezeService.sha256(raw)
				.equals(context.current().getProcessParameterSnapshotFingerprint()),
				"原工序未冻结可核对的正式工艺参数标准");
		JsonNode catalog = codec.objectDocument(raw, 1024 * 1024);
		require("ROUTE_NODE_V2".equals(catalog.path("snapshotSchemaVersion").asText()) && catalog.path("available").asBoolean()
				&& catalog.path("processRouteId").asLong() == task.getProcessRouteId()
				&& arrange.getRouteCode().equals(catalog.path("routeNodeProcesses").path(arrange.getSourceRouteNodeCode()).asText())
				&& catalog.path("standardId").asLong() > 0 && catalog.path("versionNo").asInt() > 0
				&& catalog.path("contentFingerprint").asText().matches("[0-9a-f]{64}"),
				"原工序的已发布标准、路线和节点归属不一致");
		var materialReply = materials.getDetails(arrange.getMatCode());
		var material = materialReply == null ? null : materialReply.getData();
		require(materialReply != null && materialReply.isOk() && material != null && Boolean.TRUE.equals(material.getStatus())
				&& Objects.equals(material.getTenantId(), org.tenant()) && org.factory().equals(material.getFactoryCode())
				&& arrange.getMatCode().equals(material.getMaterialCode()), "无法确认原生产物料计量单位");
		String unit = codec.code(material.getBasicUnit(), "实际生产物料单位", 100);
		List<Parameter> parameters = parameters(catalog, arrange.getSourceRouteNodeCode());
		String key = codec.fingerprint("MES_FURNACE_STANDARD_V1", codec.snapshot(List.of(task.getProcessRouteId(),
				arrange.getSourceRouteNodeCode(), catalog.path("standardId").asText(), catalog.path("versionNo").asInt(),
				catalog.path("contentFingerprint").asText(), unit, parameters)));
		return new Standard(new Site(task.getProcessRouteId(), arrange.getSourceRouteNodeCode(),
				arrange.getPlannedDeviceCode(), arrange.getActualWorksiteCode()), key, parameters);
	}

	/** 整件装炉量来自该标签的真实合格前序，而非派工计划量或扫码者自填归属。 */
	Source source(MesTaskArrangeEntity arrange, String identifier, int quantity) {
		ReportModeEnum mode = mode(arrange);
		var graph = nodeGate.validate(arrange, mode, identifier, false, BigDecimal.valueOf(quantity));
		var parents = graph.predecessors();
		require(!parents.isEmpty(), "装炉需要原标识通过全部直接前序");
		var actual = reports.selectList(new LambdaQueryWrapper<MesTaskReportEntity>()
				.eq(MesTaskReportEntity::getTenantId, arrange.getTenantId())
				.eq(MesTaskReportEntity::getFactoryCode, arrange.getFactoryCode())
				.eq(MesTaskReportEntity::getTaskCode, arrange.getTaskCode())
				.eq(MesTaskReportEntity::getTransferCode, identifier));
		require(actual.stream().noneMatch(r -> MesPredecessorPassEvidence.matches(r, graph.current(), identifier)),
				"此实物已在本工序有效报工，不能再装炉");
		List<String> originals = new ArrayList<>();
		for (var parent : parents) {
			var eligible = actual.stream().filter(report -> MesPredecessorPassEvidence.matches(report, parent, identifier)
					&& quantityAvailable(report, quantity)).toList();
			require(eligible.size() == 1, "前序 " + parent.getCode() + " 缺唯一足量的正式合格原件");
			originals.add(eligible.get(0).getId().toString());
		}
		if (mode == ReportModeEnum.ONE_CODE) {
			require(quantity == 1, "单件标识每次载入一件实际实物");
			return new Source(null, List.copyOf(originals));
		}
		var cards = travelers.selectList(new LambdaQueryWrapper<MesTravelerEntity>()
				.eq(MesTravelerEntity::getTenantId, arrange.getTenantId())
				.eq(MesTravelerEntity::getFactoryCode, arrange.getFactoryCode())
				.eq(MesTravelerEntity::getTravelerCode, identifier).last("LIMIT 2"));
		require(cards.size() == 1 && "ACTIVE".equals(cards.get(0).getStatus())
				&& arrange.getTaskCode().equals(cards.get(0).getTaskCode()) && arrange.getMatCode().equals(cards.get(0).getMatCode()),
				"流转卡未唯一归属本工厂原工单和物料");
		BigDecimal available = travelerQuantities.requireAvailable(arrange, parents, identifier, BigDecimal.valueOf(quantity));
		require(available != null && available.compareTo(BigDecimal.valueOf(quantity)) == 0,
				"整张实物流转卡须按当前工序全部可用量装炉，请先核对该卡余量");
		return new Source(cards.get(0).getId(), List.copyOf(originals));
	}

	/** 真实放行依据须覆盖本次件数，避免仅有原过站记录但仍待检的实物入炉。 */
	private boolean quantityAvailable(MesTaskReportEntity row, int quantity) {
		BigDecimal available = row.getQualityReleasedNum();
		if ("NOT_REQUIRED".equals(row.getQualityQuantityStatus())) {
			available = Objects.requireNonNullElse(row.getEffectiveReportNum(), row.getReportNum());
		}
		else if (!Set.of("PARTIAL", "RELEASED").contains(Objects.toString(row.getQualityQuantityStatus(), ""))) {
			return false;
		}
		return available != null && available.compareTo(BigDecimal.valueOf(quantity)) >= 0;
	}

	/** 现场读数仅应用原标准允许的一次区间判定，持续采样与合格率由其原采集门承担。 */
	private List<Parameter> parameters(JsonNode catalog, String node) {
		var entries = catalog.path("parameters");
		require(entries.isArray(), "原工艺标准缺参数原件");
		var result = new ArrayList<Parameter>();
		var identifiers = new HashSet<String>();
		for (var entry : entries) {
			if (!entry.path("required").asBoolean()) {
				continue;
			}
			String identifier = codec.code(entry.path("identifier").asText(), "原测量参数标识", 100);
			String type = entry.path("dataType").asText();
			require(node.equals(entry.path("routeNodeCode").asText()) && identifiers.add(identifier)
					&& Set.of("DECIMAL", "INTEGER").contains(type) && "RANGE".equals(entry.path("aggregationMode").asText())
					&& entry.path("minimumSampleCount").asInt(1) == 1
					&& entry.path("continuousDeviationSeconds").asInt(0) == 0
					&& entry.path("maximumNonGoodRatePct").decimalValue().signum() == 0,
					"原参数 " + identifier + " 需要实际连续采样或其他判定方式，请沿对应参数处理入口");
			String lower = number(entry.get("lowerLimit"));
			String upper = number(entry.get("upperLimit"));
			require(lower != null || upper != null, "原参数 " + identifier + " 缺少批准的数值上下限");
			result.add(new Parameter(identifier, entry.path("parameterName").asText(identifier),
					entry.path("unit").asText(null), type, lower, upper));
		}
		require(!result.isEmpty(), "炉批须采用已经发布且可在现场复核的工艺参数标准");
		return List.copyOf(result);
	}

	private String number(JsonNode field) {
		require(field == null || field.isNull() || field.isNumber(), "原参数标准的上下限必须是数值");
		return field == null || field.isNull() ? null : field.decimalValue().stripTrailingZeros().toPlainString();
	}

	private MesTaskEntity task(Scope org, MesTaskArrangeEntity arrange) {
		var owner = findTask(org, arrange);
		require(owner != null, "派工未唯一归属本厂原工单和物料");
		return owner;
	}

	private MesTaskEntity findTask(Scope org, MesTaskArrangeEntity arrange) {
		var rows = tasks.selectList(new LambdaQueryWrapper<MesTaskEntity>()
				.eq(MesTaskEntity::getTenantId, org.tenant()).eq(MesTaskEntity::getFactoryCode, org.factory())
				.eq(MesTaskEntity::getCode, arrange.getTaskCode()).last("LIMIT 2"));
		return rows.size() == 1 && Objects.equals(rows.get(0).getMatCode(), arrange.getMatCode()) ? rows.get(0) : null;
	}

	private LambdaQueryWrapper<MesTaskArrangeEntity> arrangements(Scope org) {
		return new LambdaQueryWrapper<MesTaskArrangeEntity>().eq(MesTaskArrangeEntity::getTenantId, org.tenant())
				.eq(MesTaskArrangeEntity::getFactoryCode, org.factory());
	}

	private ReportModeEnum mode(MesTaskArrangeEntity arrange) {
		try {
			return ReportModeEnum.fromCodes(arrange.getReportMode(), arrange.getRouteType());
		}
		catch (IllegalArgumentException legacy) {
			return null;
		}
	}

	/** 可合炉的原批准标准和实际资源指纹，包括共同计量单位。 */
	record Standard(Site site, String key, List<Parameter> parameters) {
	}

	/** 已放行的实物直接前序。只有原业务为流转卡时存在卡账引用。 */
	record Source(Long traveler, List<String> reports) {
	}
}
