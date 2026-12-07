package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.dto.MesMoldCycleDTO.Capture;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mdm.enums.MaterialInboundAllocationMode;
import com.kitex.mom.mdm.feign.RemoteMaterialService;
import com.kitex.mom.mes.dto.MesMoldRunDTO.Basis;
import com.kitex.mom.mes.dto.MesRouteMoldCavityDTO.Layout;
import com.kitex.mom.mes.entity.MesChangeoverExecutionEntity;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.entity.MesTaskExecutionSegmentEntity;
import com.kitex.mom.mes.entity.MesWorksiteMoldEntity;
import com.kitex.mom.mes.enums.MesDeviceGateStageEnum;
import com.kitex.mom.mes.enums.MesReportChannelEnum;
import com.kitex.mom.mes.enums.ReportModeEnum;
import com.kitex.mom.mes.enums.WorksiteTypeEnum;
import com.kitex.mom.mes.mapper.MesChangeoverExecutionMapper;
import com.kitex.mom.mes.mapper.MesProduceTaskMapper;
import com.kitex.mom.mes.mapper.MesTaskArrangeMapper;
import com.kitex.mom.mes.mapper.MesTaskExecutionSegmentMapper;
import com.kitex.mom.mes.mapper.MesTaskMapper;
import com.kitex.mom.mes.mapper.MesWorksiteMoldMapper;
import com.kitex.mom.mes.service.MesChangePointHandleService;
import com.kitex.mom.mes.service.MesDeviceGateService;
import com.kitex.mom.mes.service.MesExecutionTemplateService;
import com.kitex.mom.mes.util.MesWorksiteTriggerProjection;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Objects;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/** 取真实当前装模及派工所消费的工程布局，提交时在工单和在机行的锁内重读。 */
@Component
@RequiredArgsConstructor
class MesMoldRunPreparation {

	private final MesTaskArrangeMapper arrangements;
	private final MesTaskMapper tasks;
	private final MesProduceTaskMapper operations;
	private final MesTaskExecutionSegmentMapper segments;
	private final MesWorksiteMoldMapper mounts;
	private final MesChangeoverExecutionMapper changeovers;
	private final MesExecutionTaskLock taskLock;
	private final MesProductionTaskMutex productionMutex;
	private final MesEngineeringPackageService engineering;
	private final MesExecutionTemplateService templates;
	private final MesDeviceGateService deviceGate;
	private final MesTerminalExecutionGuard terminalGuard;
	private final MesChangePointHandleService changePoints;
	private final MesAndonProductionReleaseService andon;
	private final MesRepairProductionReleaseService repair;
	private final MesDeviceSamplingWindow samplingWindow;
	private final RemoteMaterialService materials;
	private final MesPhysicalTransformCodec codec;
	private final ObjectMapper json;

	/** 原派工现场确认页面仅作观察，提交时在相同派工下重新读取。 */
	Basis preview(long tenant, String factory, long arrangeId, MesReportChannelEnum channel) {
		return basis(tenant, factory, arrangeId, channel, null, null, true);
	}

	/** 只核本地真实在机模具与冻结报工布局。物料单位继续在正式打开与提交时读取。 */
	boolean entryAvailable(long tenant, String factory, long arrangeId, MesReportChannelEnum channel) {
		try {
			var basis = basis(tenant, factory, arrangeId, channel, null, null, false);
			return basis.layout().getCavities().stream()
					.anyMatch(cavity -> cavity != null && Boolean.TRUE.equals(cavity.getEnabled()));
		}
		catch (CheckedException unavailable) {
			return false;
		}
	}

	/** 原报工请求锁在前，当前事务锁定工单及实际在机模具后核对冻结依据。 */
	Basis forSubmit(long tenant, String factory, long arrangeId, MesReportChannelEnum channel, boolean hasGood,
			String manualOverrideReason) {
		return basis(tenant, factory, arrangeId, channel, new PostingCheck(hasGood, manualOverrideReason), null, true);
	}

	/** 受信设备内部采集只核真实加工身份及计量窗口，不发起报工或代替操作员确认。 */
	Basis forCapture(long tenant, String factory, long arrangeId, Capture measurement, LocalDateTime from,
			LocalDateTime until) {
		return basis(tenant, factory, arrangeId, null, null,
				new MeasurementWindow(measurement.arrangeCode(), measurement.deviceCode(), from, until), false);
	}

	private Basis basis(long tenant, String factory, long arrangeId, MesReportChannelEnum channel, PostingCheck posting,
			MeasurementWindow measurement, boolean readUnit) {
		boolean writing = posting != null || measurement != null;
		var query = new LambdaQueryWrapper<MesTaskArrangeEntity>()
				.eq(MesTaskArrangeEntity::getTenantId, tenant)
				.eq(MesTaskArrangeEntity::getFactoryCode, factory)
				.eq(MesTaskArrangeEntity::getId, arrangeId);
		MesTaskArrangeEntity owner = null;
		if (measurement != null) {
			// IoT 计量沿原事件和实际组织。先取原工单互斥，再锁派工，避免与换单及原报工交错。
			owner = arrangements.selectOne(query);
			require(owner != null, "当前工厂未找到原设备派工");
			productionMutex.lock(owner.getTaskCode());
		}
		else if (posting != null) {
			owner = taskLock.arrange(arrangeId);
		}
		if (writing) {
			query.last("FOR UPDATE");
		}
		var arrange = arrangements.selectOne(query);
		require(arrange != null, "当前工厂未找到实际派工");
		if (writing) {
			taskLock.assertArrange(owner, arrange);
		}

		MesReportParentStateGuard.validateDispatch(arrange, false);
		require(arrange.getStartTime() != null, "派工缺实际开工时刻");
		if (measurement == null) {
			require(StrUtil.isNotBlank(arrange.getWorkerCode())
					&& StrUtil.splitTrim(arrange.getWorkerCode(), ',').contains(SecurityUtils.getUser().getUsername()),
					"当前作业员未归属该派工");
		}
		var contract = templates.contract(arrange);
		require(ReportModeEnum.fromCodes(arrange.getReportMode(), arrange.getRouteType()) == ReportModeEnum.QUANTITY
				&& contract.getAllowedTriggers().contains("MANUAL")
				&& "NONE".equals(contract.getIdentifierNodePolicy().getAction()), "此处模穴报工适用已开放人工数量报工的普通派工");
		if (measurement == null) {
			boolean channelAllowed = channel == MesReportChannelEnum.MOBILE
					? Boolean.TRUE.equals(contract.getMobileAllowed()) : Boolean.TRUE.equals(contract.getStationAllowed());
			require(channelAllowed, "当前生产执行模板未开放此终端报工");
		}

		var task = tasks.selectOne(new LambdaQueryWrapper<MesTaskEntity>()
				.eq(MesTaskEntity::getTenantId, tenant)
				.eq(MesTaskEntity::getFactoryCode, factory)
				.eq(MesTaskEntity::getCode, arrange.getTaskCode())
				.last(writing ? "FOR UPDATE" : ""));
		require(task != null && !"REWORK".equals(task.getResourceType()) && Objects.equals(task.getMatCode(), arrange.getMatCode()),
				"逐穴报工须沿原普通工单的整件产出");
		require(MesBatchInboundAllocation.mode(task) == MaterialInboundAllocationMode.WHOLE_IN_ORDER, "物料须采用整件计量");
		var parent = currentOperation(arrange, task, writing);
		String worksite = codec.code(arrange.getActualWorksiteCode(), "实际接收工位", 100);
		String device = codec.code(arrange.getPlannedDeviceCode(), "派工设备", 100);
		var lastChangeover = lastChangeover(tenant, factory, device, writing);
		var mountQuery = new LambdaQueryWrapper<MesWorksiteMoldEntity>()
				.eq(MesWorksiteMoldEntity::getTenantId, tenant)
				.eq(MesWorksiteMoldEntity::getFactoryCode, factory)
				.eq(MesWorksiteMoldEntity::getWorksiteCode, worksite)
				.eq(MesWorksiteMoldEntity::getDeviceCode, device)
				.last(writing ? "LIMIT 2 FOR SHARE NOWAIT" : "LIMIT 2");
		var inUse = mounts.selectList(mountQuery);
		require(inUse.size() == 1, "请在原派工的实际接收工位核对唯一在机模具");
		var mount = inUse.get(0);
		String mold = codec.code(mount.getMoldCode(), "在机模具", 100);
		var segment = currentSegment(arrange, worksite, device);
		LocalDateTime started = segment == null ? arrange.getStartTime() : segment.getStartTime();
		if (measurement != null) {
			require(MesWorksiteTriggerProjection.forExecution(parent, arrange) == WorksiteTypeEnum.MANUAL,
					"设备模次供操作员确认逐穴报工，实际工位须配置为人工报工");
			require(arrange.getCode().equals(measurement.arrangeCode()) && device.equals(measurement.deviceCode()),
					"采集信号的原设备或派工与实际加工不一致");
			require(mount.getCreateTime() != null && !measurement.from().isBefore(mount.getCreateTime())
					&& (mount.getUpdateTime() == null || !measurement.from().isBefore(mount.getUpdateTime()))
					&& !measurement.from().isBefore(started)
					&& (lastChangeover == null || (lastChangeover.getCompletedTime() != null
					&& !measurement.from().isBefore(lastChangeover.getCompletedTime()))),
					"设备读数跨越开工、停复工或换模边界，请核对该生产段的原起止读数");
			samplingWindow.require(arrange, measurement.until(), measurement.from(), false);
		}
		if (posting != null && !posting.hasGood()) {
			validateWithoutGood(arrange, parent, worksite, device, posting.manualOverrideReason());
		}
		String node = codec.code(arrange.getSourceRouteNodeCode(), "已冻结稳定节点", 64);
		var original = engineering.readIssuedOriginal(task);
		Layout layout = layout(original.routeSnapshot(), node, arrange.getRouteCode(), mold);
		require(layout.equals(layout(task.getProcessRouteSnapshot(), node, arrange.getRouteCode(), mold)),
				"工单模穴与其原发布工程不一致");

		// 菜单资格和设备计量不使用物料服务；正式报工准备与提交仍核实际单位。
		String unit = readUnit ? reportUnit(tenant, factory, task.getMatCode()) : null;
		return new Basis(Long.toString(tenant), factory, Long.toString(arrangeId), arrange.getCode(), task.getCode(),
				arrange.getProduceTaskCode(), node, task.getMatCode(), unit,
				worksite, device, mount.getId().toString(), mold,
				lastChangeover == null ? null : lastChangeover.getId().toString(), task.getEngineeringReleaseId().toString(),
				segment == null ? null : segment.getId().toString(), started.toString(), layout);
	}

	/** 在实名报工上下文中读取本工厂实际物料及当前正式报工单位。 */
	private String reportUnit(long tenant, String factory, String materialCode) {
		var response = materials.getDetails(materialCode);
		var material = response == null ? null : response.getData();
		require(response != null && response.isOk() && material != null && Boolean.TRUE.equals(material.getStatus())
				&& Objects.equals(material.getTenantId(), tenant) && factory.equals(material.getFactoryCode())
				&& materialCode.equals(material.getMaterialCode()), "无法核到本工厂真实产出物料");
		return codec.code(material.getBasicUnit(), "原报工单位", 100);
	}

	/** 原换模持设备锁先于在机行。疑似 TPM 已执行的未决换型同样阻断旧模具报工。 */
	private MesChangeoverExecutionEntity lastChangeover(long tenant, String factory, String device, boolean writing) {
		if (writing) {
			changeovers.lockDevice(device);
		}
		require(changeovers.selectCount(changeoverScope(tenant, factory, device)
				.eq(MesChangeoverExecutionEntity::getStatus, "STARTED")) == 0, "设备有未结束换型，请先核对换模原账");
		return changeovers.selectOne(changeoverScope(tenant, factory, device)
				.eq(MesChangeoverExecutionEntity::getStatus, "COMPLETED")
				.orderByDesc(MesChangeoverExecutionEntity::getId).last("LIMIT 1"));
	}

	private LambdaQueryWrapper<MesChangeoverExecutionEntity> changeoverScope(long tenant, String factory, String device) {
		return new LambdaQueryWrapper<MesChangeoverExecutionEntity>()
				.eq(MesChangeoverExecutionEntity::getTenantId, tenant)
				.eq(MesChangeoverExecutionEntity::getFactoryCode, factory)
				.eq(MesChangeoverExecutionEntity::getDeviceCode, device);
	}

	/** 和原报工一致，从本厂唯一工序任务核对父状态和冻结路线。 */
	private MesProduceTaskEntity currentOperation(MesTaskArrangeEntity arrange, MesTaskEntity task, boolean writing) {
		var matches = operations.selectList(new LambdaQueryWrapper<MesProduceTaskEntity>()
				.eq(MesProduceTaskEntity::getTenantId, arrange.getTenantId())
				.eq(MesProduceTaskEntity::getFactoryCode, arrange.getFactoryCode())
				.eq(MesProduceTaskEntity::getCode, arrange.getProduceTaskCode())
				.last(writing ? "LIMIT 2 FOR UPDATE" : "LIMIT 2"));
		require(matches.size() == 1, "当前工厂未找到唯一的实际工序任务");
		var parent = matches.get(0);
		MesReportParentStateGuard.validate(arrange, task, parent, false);
		return parent;
	}

	/** 纯不良及未出件也须沿原派工经过设备、现场异常和人工接管门。 */
	private void validateWithoutGood(MesTaskArrangeEntity arrange, MesProduceTaskEntity parent, String worksite,
			String device, String manualOverrideReason) {
		terminalGuard.assertUnoccupied(arrange);
		changePoints.assertReportAllowed(arrange);
		andon.assertAllowed(arrange, "模穴报工");
		repair.assertAllowed(arrange, "模穴报工");
		if (MesWorksiteTriggerProjection.forExecution(parent, arrange) == WorksiteTypeEnum.AUTO) {
			require(StrUtil.isNotBlank(manualOverrideReason), "自动报工工位人工接管时必须填写原因");
			samplingWindow.requireCounterStoppedForTakeover(arrange);
		}
		var decision = deviceGate.check(MesDeviceGateStageEnum.REPORT, arrange, device, worksite);
		require(Boolean.TRUE.equals(decision.getAllowed()), "设备运行门阻断报工：" + decision.getMessage());
	}

	/** 有停复工记录的派工须对应唯一当前加工段，旧页面在新的实际加工段不能继续提交。 */
	private MesTaskExecutionSegmentEntity currentSegment(MesTaskArrangeEntity arrange, String worksite, String device) {
		var records = segments.selectList(new LambdaQueryWrapper<MesTaskExecutionSegmentEntity>()
				.eq(MesTaskExecutionSegmentEntity::getTenantId, arrange.getTenantId())
				.eq(MesTaskExecutionSegmentEntity::getFactoryCode, arrange.getFactoryCode())
				.eq(MesTaskExecutionSegmentEntity::getArrangeId, arrange.getId())
				.orderByDesc(MesTaskExecutionSegmentEntity::getSegmentNo).last("LIMIT 2"));
		if (records.isEmpty()) {
			return null;
		}
		var active = records.get(0);
		require("RUN".equals(active.getSegmentType()) && "OPEN".equals(active.getStatus())
				&& active.getStartTime() != null && active.getEndTime() == null
				&& worksite.equals(active.getStationCode()) && device.equals(active.getDeviceCode())
				&& (records.size() == 1 || !"OPEN".equals(records.get(1).getStatus())), "实际派工的加工段、设备或工位不一致");
		return active;
	}

	/** 原节点和模具编码必须在该同版完整快照内唯一，缺布局的历史单保留原执行方式。 */
	private Layout layout(String snapshot, String node, String process, String mold) {
		try {
			JsonNode route = json.readTree(snapshot);
			require(route != null && route.isArray(), "工单的原工艺路线须为已冻结节点清单");
			JsonNode selected = null;
			for (var row : route) {
				if (node.equals(row.path("routeNodeCode").asText())) {
					require(selected == null && Objects.equals(process, row.path("processCode").asText()),
							"原工程的稳定节点或主工序归属不唯一");
					selected = row;
				}
			}
			require(selected != null && selected.path("mdmProcessProcedureMoldList").isArray(), "原工程缺该节点的模具绑定");
			JsonNode raw = null;
			for (var row : selected.path("mdmProcessProcedureMoldList")) {
				if (mold.equals(row.path("moldCode").asText())) {
					require(raw == null, "同节点模具在原工程中重复");
					raw = row.path("cavityLayout");
				}
			}
			require(raw != null && raw.isObject(), "原发布工程未冻结该在机模具的穴位");
			var result = json.treeToValue(raw, Layout.class);
			require(result != null && result.getRevision() > 0 && result.getCavities() != null
					&& !result.getCavities().isEmpty() && result.getCavities().size() <= 64, "原模具的穴位布局不完整");
			return result;
		}
		catch (JsonProcessingException failure) {
			throw new CheckedException("原工艺路线或模穴布局无法完整解析", failure);
		}
	}

	/** 写入特有的门禁参数，查看时不触发设备门记录。 */
	private record PostingCheck(boolean hasGood, String manualOverrideReason) {
	}

	/** 已解析的实测窗口，适用本事务锁定的实际派工。 */
	private record MeasurementWindow(String arrangeCode, String deviceCode, LocalDateTime from, LocalDateTime until) {
	}
}
