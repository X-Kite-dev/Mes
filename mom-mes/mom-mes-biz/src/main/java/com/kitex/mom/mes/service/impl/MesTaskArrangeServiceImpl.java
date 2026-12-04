package com.kitex.mom.mes.service.impl;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.date.DateUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.service.MomUser;
import com.kitex.common.security.component.PermissionService;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.common.seq.api.feign.RemoteSeqConfigService;
import com.kitex.mom.mdm.dto.MdmToolingAvailabilityQueryDTO;
import com.kitex.mom.mdm.dto.MdmToolingCandidateDTO;
import com.kitex.mom.mdm.dto.MdmToolingUsageLineDTO;
import com.kitex.mom.mdm.dto.MdmToolingUsageRequestDTO;
import com.kitex.mom.mdm.dto.MdmToolingUsageResultDTO;
import com.kitex.mom.mdm.entity.MdmDeviceEntity;
import com.kitex.mom.mdm.feign.RemoteDeviceService;
import com.kitex.mom.mdm.feign.RemoteMdmToolingService;
import com.kitex.mom.mdm.feign.RemoteWorkCenterService;
import com.kitex.mom.mes.batch.BatchGenerator;
import com.kitex.mom.mes.batch.BatchGeneratorService;
import com.kitex.mom.mes.dto.*;
import com.kitex.mom.mes.entity.*;
import com.kitex.mom.mes.enums.MesDeviceGateStageEnum;
import com.kitex.mom.mes.enums.MesProduceTaskStatusEnum;
import com.kitex.mom.mes.enums.MesTaskStatusEnum;
import com.kitex.mom.mes.enums.ReportModeEnum;
import com.kitex.mom.mes.mapper.*;
import com.kitex.mom.mes.service.*;
import com.kitex.mom.mes.util.MesFrozenExecutionGraph;
import com.kitex.mom.mes.util.MesFrozenBomProjection;
import com.kitex.mom.mes.util.MesWorksiteTriggerProjection;
import com.kitex.mom.mes.util.MesTaskUtils;
import com.kitex.mom.plan.feign.RemotePlnIssueService;
import com.kitex.mom.tpm.api.feign.RemoteDeviceCheckService;
import com.kitex.mom.tpm.api.feign.RemoteTpmDeviceService;
import com.kitex.mom.tpm.dto.DeviceChangeMoldDto;
import com.kitex.mom.tpm.dto.DeviceCheckTaskStartDto;
import com.kitex.mom.tpm.dto.TpmDevicePauseCommand;
import com.kitex.mom.tpm.dto.TpmDevicePauseReceipt;
import com.kitex.mom.mes.vo.MesDispatchAllocationVO;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import java.util.function.Consumer;

/**
 * 生产派工
 *
 * @author kitex
 * @since 2025-05-06
 */
@Service
@AllArgsConstructor
public class MesTaskArrangeServiceImpl extends ServiceImpl<MesTaskArrangeMapper, MesTaskArrangeEntity> implements MesTaskArrangeService {

    /** 工站设备页可用的派工状态，查询和从该页提交开机使用同一口径。 */
    private static final List<String> STATION_DEVICE_STATES = List.of(MesProduceTaskStatusEnum.RECEIVE.name(),
            MesProduceTaskStatusEnum.PRODUCT.name(), MesProduceTaskStatusEnum.PAUSE.name());

    private final MesTaskService mesTaskService;
    private final MesProduceTaskService produceTaskService;
    private final RemoteSeqConfigService remoteSeqConfigService;
    private final MesWarehouseFeedService feedService;
    private final RemoteWorkCenterService workCenterService;
    private final RemoteDeviceService deviceService;
    private final BatchGeneratorService batchGeneratorService;
    private final RemoteTpmDeviceService remoteTpmDeviceService;
    private final MesStationPowerJournal stationPowerJournal;
    private final RemoteDeviceCheckService remoteDeviceCheckService;
    private final MesWorksiteMoldService worksiteMoldService;
    private final MesTaskDeviceRecordService deviceRecordService;
    private final RemotePlnIssueService remotePlnIssueService;
    private final RemoteMdmToolingService remoteMdmToolingService;
    private final MesToolingExecutionMapper toolingExecutionMapper;
    private final MesPieceReworkTooling pieceReworkTooling;
    private final MesQualityGateService qualityGateService;
    private final MesQualityQuantityService qualityQuantityService;
    private final MesDeviceGateService deviceGateService;
    private final MesSopExecutionService sopExecutionService;
    private final MesMaterialStartGateService materialStartGate;
    private final MesAndonProductionReleaseService andonProductionReleaseService;
    private final MesRepairProductionReleaseService repairProductionReleaseService;
    private final MesRepairResumeEventService repairResumeEventService;
    private final MesChangePointHandleService changePointHandleService;
    private final MesDispatchReturnService dispatchReturnService;
    private final MesTaskExecutionSegmentMapper executionSegmentMapper;
    private final MesChangeoverExecutionMapper changeoverExecutionMapper;
    private final MesExecutionTemplateService executionTemplateService;
    private final MesActualFactoryAccessService actualFactoryAccess;
    private final MesIdentifierBindingGroupService identifierBindingGroupService;
    private final MesManualLaborStandardChangeService manualLaborChanges;
    private final MesPlanLaborStandardService planLaborStandards;
    private final MesExecutionTaskLock executionTaskLock;
    private final MesTerminalExecutionGuard terminalExecutionGuard;
    private final MesStartContractGuard startContractGuard;
    private final MesWorkpieceTimeService workpieceTimeService;
    private final MesDispatchCorrectionMapper correctionMapper;
    private final MesDispatchCompletionGuard completionGuard;
	private final MesDispatchAllocationLedger allocationLedger;
	private final MesSplitToolingSettlement splitToolingSettlement;
	private final PermissionService permissionService;
	private final MesDispatchWorksites worksites;
	private final MesOutsourceReportInput outsourceReportInput;
	private final MesPackagingExecutionService packagingExecution;
	private final MesBatchReworkDispatchAuthority batchReworkDispatches;
	private final MesBatchReworkExecutionHold batchReworkExecutionHold;
	private final MesBatchReworkStationAuthority batchReworkStations;
	private final MesBatchReworkStartAuthority batchReworkStarts;
	private final MesBatchReworkFinishAuthority batchReworkFinishes;
	private final PlatformTransactionManager transactionManager;

    private static String workbenchFilter(String value, int maxLength, String label) {
        String normalized = StrUtil.trimToNull(value);
        if (normalized != null && normalized.length() > maxLength) {
            throw new CheckedException(label + "过长");
        }
        return normalized;
    }

    @Override
    @Transactional(readOnly = true)
    public IPage<MesDispatchWorkbenchDTO> workbenchPage(long current, long size, String taskCode,
                                                        String matCode, String workshopCode, String status) {
        String factory = actualFactoryAccess.require("read");
        Long tenant = TenantContextHolder.getTenantId();
        if (current < 1 || size < 1 || size > 100) {
            throw new CheckedException("分页参数不合法，单页最多查询100条工单");
        }
        taskCode = workbenchFilter(taskCode, 100, "工单编码");
        matCode = workbenchFilter(matCode, 100, "物料编码");
        workshopCode = workbenchFilter(workshopCode, 100, "车间编码");
        status = workbenchFilter(status, 30, "工单状态");
        if (status != null) {
            try {
                MesTaskStatusEnum.valueOf(status);
            } catch (IllegalArgumentException exception) {
                throw new CheckedException("工单状态不合法");
            }
        }

        LambdaQueryWrapper<MesTaskEntity> filter = new LambdaQueryWrapper<MesTaskEntity>()
                .eq(MesTaskEntity::getTenantId, tenant)
                .eq(MesTaskEntity::getFactoryCode, factory)
                .eq(MesTaskEntity::getDelFlag, "0")
                .like(StrUtil.isNotBlank(taskCode), MesTaskEntity::getCode, taskCode)
                .like(StrUtil.isNotBlank(matCode), MesTaskEntity::getMatCode, matCode)
                .eq(StrUtil.isNotBlank(workshopCode), MesTaskEntity::getWorkshopCode, workshopCode)
                .eq(StrUtil.isNotBlank(status), MesTaskEntity::getStatus, status)
                .select(MesTaskEntity::getId, MesTaskEntity::getCode, MesTaskEntity::getStatus, MesTaskEntity::getReworkRequestId,
                        MesTaskEntity::getMatCode, MesTaskEntity::getMatName,
                        MesTaskEntity::getWorkshopCode, MesTaskEntity::getWorkshopName,
                        MesTaskEntity::getNoticeNum, MesTaskEntity::getCompleteNum,
                        MesTaskEntity::getPlanStartDate, MesTaskEntity::getPlanEndDate)
                .orderByDesc(MesTaskEntity::getCreateTime)
                .orderByDesc(MesTaskEntity::getId);
        IPage<MesTaskEntity> orders = mesTaskService.page(new Page<>(current, size), filter);
        Page<MesDispatchWorkbenchDTO> result = new Page<>(current, size, orders.getTotal());
        if (orders.getRecords().isEmpty()) {
            return result;
        }

        List<String> codes = orders.getRecords().stream().map(MesTaskEntity::getCode).distinct().toList();
        Map<String, MesDispatchWorkbenchDTO.ProcessCount> processes = baseMapper
                .countProcessTasks(tenant, factory, codes).stream()
                .collect(Collectors.toMap(MesDispatchWorkbenchDTO.ProcessCount::getTaskCode, item -> item));
        Map<String, MesDispatchWorkbenchDTO.DispatchSummary> dispatches = baseMapper
                .summarizeDispatches(tenant, factory, codes).stream()
                .collect(Collectors.toMap(MesDispatchWorkbenchDTO.DispatchSummary::getTaskCode, item -> item));
		List<Long> batchCandidates = orders.getRecords().stream()
				.filter(order -> "ISSUE".equals(order.getStatus()) && MesBatchReworkPlanAuthority.owns(order))
				.map(MesTaskEntity::getId)
				.toList();
		Set<Long> readyBatches = batchReworkDispatches.readyWorkOrders(tenant, factory, batchCandidates);
        List<MesDispatchWorkbenchDTO> rows = new ArrayList<>(orders.getRecords().size());
        for (MesTaskEntity order : orders.getRecords()) {
            MesDispatchWorkbenchDTO.ProcessCount process = processes.get(order.getCode());
            MesDispatchWorkbenchDTO.DispatchSummary dispatch = dispatches.get(order.getCode());
			boolean nativeBatchRework = MesBatchReworkPlanAuthority.owns(order);
            rows.add(new MesDispatchWorkbenchDTO()
                    .setTaskCode(order.getCode()).setStatus(order.getStatus())
					.setTaskId(order.getId().toString())
					.setNativeBatchRework(nativeBatchRework)
					.setDispatchBlocked(nativeBatchRework && !readyBatches.contains(order.getId()))
                    .setMatCode(order.getMatCode()).setMatName(order.getMatName())
                    .setWorkshopCode(order.getWorkshopCode()).setWorkshopName(order.getWorkshopName())
                    .setNoticeNum(order.getNoticeNum()).setCompleteNum(order.getCompleteNum())
                    .setPlanStartDate(order.getPlanStartDate()).setPlanEndDate(order.getPlanEndDate())
                    .setProcessTaskCount(process == null ? 0L : process.getProcessTaskCount())
                    .setActiveProcessCount(dispatch == null ? 0L : dispatch.getActiveProcessCount())
                    .setDispatchCount(dispatch == null ? 0L : dispatch.getDispatchCount())
                    .setActiveDispatchCount(dispatch == null ? 0L : dispatch.getActiveDispatchCount())
                    .setLatestDispatchTime(dispatch == null ? null : dispatch.getLatestDispatchTime()));
        }
        result.setRecords(rows);
        return result;
    }

	/** 旧无原号入口不能创建新配额，请使用正式派工命令及其永久回执。 */
	@Override
	public void arrange(MesTaskArrangeDTO dto) {
		throw new CheckedException("派工入口已升级，请通过派工分配页面按稳定原号提交");
	}

	/** 多班次须与全部分配行共用一个稳定命令，不能由服务端临时生成原号。 */
	@Override
	public void arrangeBatch(List<MesTaskArrangeDTO> batches) {
		throw new CheckedException("多班次派工入口已升级，请通过派工分配页面提交完整原命令");
	}

	/**
	 * {@inheritDoc}
	 * 本方法仅负责真实派工出生，不创建另一套命令；提交时数据库再核回调原账全集。
	 */
	@Override
	@Transactional(propagation = Propagation.MANDATORY, isolation = Isolation.READ_COMMITTED,
			rollbackFor = Exception.class)
	public List<MesTaskArrangeEntity> arrangeAllocated(String taskCode, List<MesDispatchAllocationDTO.Line> lines,
			Consumer<List<MesTaskArrangeEntity>> beforeSave, boolean batchReworkAuthorized) {
		if (lines == null || lines.isEmpty() || lines.size() > 200 || beforeSave == null) {
			throw new CheckedException("派工分配必须有1至200行及同事务永久出生回调");
		}
		Set<String> keys = new HashSet<>();
		List<MesTaskArrangeEntity> entries = new ArrayList<>();
		for (var line : lines) {
			if (line == null || StrUtil.isBlank(line.getAllocationKey()) || !keys.add(line.getAllocationKey())
					|| StrUtil.isBlank(line.getProduceTaskCode()) || StrUtil.isBlank(line.getShiftCode())
					|| line.getQuantity() == null || line.getQuantity().signum() <= 0) {
				throw new CheckedException("派工分配行标识、原工序、班次及正配额必须完整且标识唯一");
			}
			entries.add(new MesTaskArrangeEntity().setProduceTaskCode(line.getProduceTaskCode())
					.setWorkerCode(line.getWorkerCode()).setWorkerName(line.getWorkerName())
					.setWorksiteCodes(line.getWorksiteCodes()));
		}
		MesTaskArrangeDTO dto = new MesTaskArrangeDTO();
		dto.setCode(taskCode);
		dto.setShiftCode(lines.get(0).getShiftCode());
		dto.setShiftName(lines.get(0).getShiftName());
		dto.setTaskArrangeList(entries);
		return arrangeInternal(dto, null, lines, beforeSave, batchReworkAuthorized);
	}

	@Override
	@Transactional(rollbackFor = Exception.class)
	public void arrangeCorrection(MesTaskArrangeDTO dto, Long correctionId) {
		if (correctionId == null) throw new CheckedException("修正补派必须提供精确申请");
		arrangeInternal(dto, correctionId, null, null, false);
	}

	private List<MesTaskArrangeEntity> arrangeInternal(MesTaskArrangeDTO dto, Long correctionId,
			List<MesDispatchAllocationDTO.Line> allocationLines, Consumer<List<MesTaskArrangeEntity>> beforeSave,
			boolean batchReworkAuthorized) {
		String factory = actualFactoryAccess.require("write");
		Long tenant = TenantContextHolder.getTenantId();
		if (dto == null || StrUtil.isBlank(dto.getCode()) || StrUtil.isBlank(dto.getShiftCode())) {
			throw new CheckedException("请选择生产工单和派工班次");
		}
		// 先取稳定工单锁再查重；不提前反向锁历史派工，保持现有报工入口安全。
		identifierBindingGroupService.lockDispatchTask(dto.getCode());
		long existCount = this.count(new LambdaQueryWrapper<MesTaskArrangeEntity>()
				.eq(MesTaskArrangeEntity::getTenantId, tenant)
				.eq(MesTaskArrangeEntity::getFactoryCode, factory)
				.eq(MesTaskArrangeEntity::getShiftCode, dto.getShiftCode())
				.eq(MesTaskArrangeEntity::getTaskCode, dto.getCode())
				.notIn(MesTaskArrangeEntity::getStatus,
						MesProduceTaskStatusEnum.CLOSE.name(), MesProduceTaskStatusEnum.FINISH.name()));
		if (allocationLines == null && correctionId == null && existCount > 0) {
			throw new RuntimeException("该班次已完成派工,无法重复派工");
		}
		MomUser currentUser = SecurityUtils.getUser();
		MesTaskArrangeEntity correctionSource = null;
		if (correctionId != null) {
			var correction = correctionMapper.lockedRequest(tenant, factory, correctionId);
			if (correction == null || !"SUBMITTED".equals(correction.getStatus())
					|| Objects.equals(correction.getApplicantId(), currentUser.getId())
					|| Objects.equals(correction.getApplicantCode(), currentUser.getUsername())
					|| !Objects.equals(correction.getTaskCode(), dto.getCode())
					|| !Objects.equals(correction.getTargetShiftCode(), dto.getShiftCode())
					|| !Objects.equals(correction.getTargetShiftName(), dto.getShiftName())
					|| dto.getTaskArrangeList() == null || dto.getTaskArrangeList().size() != 1) {
				throw new CheckedException("仅异人审批原待审修正可补派精确目标");
			}
			var old = correctionMapper.arrange(tenant, factory, correction.getArrangeId());
			correctionSource = old;
			var input = dto.getTaskArrangeList().get(0);
			if (old == null || !"CLOSE".equals(old.getStatus()) || !Objects.equals(old.getTaskCode(), dto.getCode())
					|| !Objects.equals(old.getProduceTaskCode(), correction.getProduceTaskCode())
					|| !Objects.equals(input.getProduceTaskCode(), correction.getProduceTaskCode())
					|| !Objects.equals(input.getWorkerCode(), old.getWorkerCode())
					|| !Objects.equals(input.getWorkerName(), old.getWorkerName())
					|| !Objects.equals(input.getWorksiteCodes(), correction.getTargetWorksiteCodes())
					|| correctionMapper.replacement(tenant, factory, correctionId) != null
					|| correctionMapper.otherActive(tenant, factory, old.getTaskCode(), old.getProduceTaskCode(), old.getId()) > 0) {
				throw new CheckedException("修正来源未关闭、目标变化、已有替代或同工序活动派工");
			}
		}
		List<MesTaskArrangeEntity> taskArrangeList = dto.getTaskArrangeList();
		if (CollUtil.isEmpty(taskArrangeList) || taskArrangeList.stream().anyMatch(Objects::isNull)) {
			throw new RuntimeException("请维护派工信息");
		}

		// 与 APS 局部重排同序锁定工单和工序，避免拆派在旧预占上出生。
		List<MesTaskEntity> mainTasks = mesTaskService.list(new LambdaQueryWrapper<MesTaskEntity>()
				.eq(MesTaskEntity::getTenantId, tenant).eq(MesTaskEntity::getFactoryCode, factory)
				.eq(MesTaskEntity::getCode, dto.getCode()).last("LIMIT 2 FOR UPDATE"));
		if (mainTasks.size() != 1) {
			throw new CheckedException("当前实际组织的生产工单不存在或编码不唯一，派工失败");
		}
		MesTaskEntity mainTask = mainTasks.get(0);
		if (MesBatchReworkPlanAuthority.owns(mainTask)
				&& (!batchReworkAuthorized || allocationLines == null || allocationLines.size() != 1
				|| correctionId != null || !"ISSUE".equals(mainTask.getStatus()))) {
			throw new CheckedException("批返工仅可按原工单核实已下达实物后整批派工");
		}
		if (terminalParent(mainTask.getStatus())) {
			throw new CheckedException("已关闭或完工的生产工单不能重新派工");
		}
		// 派工不猜默认批次，也不改已下达配置；缺失规则须在生成编号及落配额前明确拒绝。
		BatchGenerator generator = batchGeneratorService.getBatchGenerator(mainTask.getBatchRuleCode());
		if (generator == null) {
			throw new CheckedException("原工单未配置有效批次类型，不能派工；请核对工单配置");
		}
		List<String> requestedProduceTaskCodes = taskArrangeList.stream()
				.map(MesTaskArrangeEntity::getProduceTaskCode)
				.filter(StrUtil::isNotBlank)
				.distinct()
				.toList();
		if (requestedProduceTaskCodes.isEmpty() || (allocationLines == null
				&& requestedProduceTaskCodes.size() != taskArrangeList.size())
				|| taskArrangeList.stream().anyMatch(item -> item == null || StrUtil.isBlank(item.getProduceTaskCode()))) {
			throw new CheckedException("派工工序任务不能为空或重复");
		}
		Map<String, MesProduceTaskEntity> produceTaskMap = produceTaskService.list(
						new LambdaQueryWrapper<MesProduceTaskEntity>()
								.eq(MesProduceTaskEntity::getTenantId, tenant)
								.eq(MesProduceTaskEntity::getFactoryCode, factory)
								.eq(MesProduceTaskEntity::getTaskCode, mainTask.getCode())
								.in(MesProduceTaskEntity::getCode, requestedProduceTaskCodes)
								.orderByAsc(MesProduceTaskEntity::getId).last("FOR UPDATE"))
				.stream().collect(Collectors.toMap(MesProduceTaskEntity::getCode, item -> item));
		if (produceTaskMap.size() != requestedProduceTaskCodes.size()) {
			throw new CheckedException("部分工序任务不存在，派工失败");
		}
		List<String> produceTaskCodes = new ArrayList<>();
		List<MesTaskArrangeEntity> finalTaskArrangeList = new ArrayList<>();

		var catalog = worksites.load(mainTask);
		Map<String, Map<String, MesDispatchAllocationVO.Worksite>> eligibleByOperation = new HashMap<>();
		for (int rowIndex = 0; rowIndex < taskArrangeList.size(); rowIndex++) {
			MesTaskArrangeEntity task = taskArrangeList.get(rowIndex);
			MesDispatchAllocationDTO.Line allocationLine = allocationLines == null ? null : allocationLines.get(rowIndex);
			MesProduceTaskEntity produceTask = produceTaskMap.get(task.getProduceTaskCode());
			if (terminalParent(produceTask.getStatus())) {
				throw new CheckedException("已关闭或完工的工序不能借补派重新打开");
			}
			if (!Objects.equals(mainTask.getCode(), produceTask.getTaskCode())) {
				throw new CheckedException("工序任务不属于当前生产工单，派工失败");
			}
			if (StrUtil.isBlank(task.getWorkerCode())) {
				throw new CheckedException("未绑定执行员工，派工失败");
			}
			if (StrUtil.isNotBlank(produceTask.getPlannedWorkerCode())
					&& !new LinkedHashSet<>(splitCsv(produceTask.getPlannedWorkerCode()))
					.equals(new LinkedHashSet<>(splitCsv(task.getWorkerCode())))) {
				throw new CheckedException(String.format("工序【%s】已由APS锁定员工【%s】，如需调整请返回APS重排",
						produceTask.getRouteName(), produceTask.getPlannedWorkerName()));
			}
			if (StrUtil.isBlank(task.getWorksiteCodes())) {
				throw new RuntimeException("未绑定工作中心，派工失败");
			}
			var allowedWorksites = eligibleByOperation.computeIfAbsent(produceTask.getCode(), ignored ->
					worksites.eligible(catalog, produceTask).stream()
							.collect(Collectors.toMap(MesDispatchAllocationVO.Worksite::code, site -> site)));
			List<String> selectedWorksites = splitCsv(task.getWorksiteCodes());
			if (selectedWorksites.isEmpty() || !allowedWorksites.keySet().containsAll(selectedWorksites)) {
				throw new CheckedException(String.format("工序【%s】所选工位已不可派，请刷新并核对启用状态、产线及 APS 资源", produceTask.getRouteName()));
			}
			if (StrUtil.isNotBlank(produceTask.getPlannedWorksiteCode())
					&& (selectedWorksites.size() != 1
					|| !produceTask.getPlannedWorksiteCode().equals(selectedWorksites.get(0)))) {
				throw new CheckedException(String.format("工序【%s】已由APS锁定工位【%s】，如需调整请返回APS重排",
						produceTask.getRouteName(), produceTask.getPlannedWorksiteName()));
			}
			MesTaskArrangeEntity newTask = new MesTaskArrangeEntity();
			BeanUtil.copyProperties(produceTask, newTask);
			// 父实体身份不继承；执行策略冻结后才生成本派工身份供永久出生回调引用。
			newTask.setId(null);
			BigDecimal assignedQuantity = produceTask.getNoticeNum();
			if (allocationLine != null) {
				assignedQuantity = allocationLine.getQuantity();
			} else if (correctionSource != null) {
				assignedQuantity = correctionSource.getNoticeNum();
			}
			newTask.setNoticeNum(assignedQuantity);
			newTask.setCreateBy(currentUser.getUsername());
			newTask.setCreateTime(LocalDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS));
			newTask.setUpdateBy(null);
			newTask.setUpdateTime(null);
			newTask.setDelFlag("0");
			// 新派工只能继承冻结配置，不能继承父工序已经发生的执行事实。
			newTask.setCompleteNum(BigDecimal.ZERO);
			newTask.setUnPassNum(BigDecimal.ZERO);
			newTask.setQualityReleasedNum(BigDecimal.ZERO);
			newTask.setStartTime(null);
			newTask.setFinishTime(null);
			newTask.setFinishHour(null);
			newTask.setActualWorksiteCode(null);
			newTask.setMaterialGateRecordId(null);
			newTask.setCorrectionRequestId(correctionId);
			newTask.setProduceTaskCode(produceTask.getCode());
			MesFrozenExecutionGraph.assertArrangement(produceTask, newTask);
			newTask.setWorkerCode(StrUtil.isNotBlank(produceTask.getPlannedWorkerCode())
					? produceTask.getPlannedWorkerCode() : task.getWorkerCode());
			newTask.setWorkerName(StrUtil.isNotBlank(produceTask.getPlannedWorkerCode())
					? produceTask.getPlannedWorkerName() : task.getWorkerName());
			newTask.setWorksiteCodes(String.join(",", selectedWorksites));
			newTask.setWorksiteNames(resolveSelectedValues(produceTask.getWorksiteCodes(),
					produceTask.getWorksiteNames(), selectedWorksites));
			newTask.setWorksiteTypes(MesWorksiteTriggerProjection.forDispatch(produceTask.getWorksiteCodes(),
					produceTask.getWorksiteTypes(), selectedWorksites));
			newTask.setPlannedStartTime(produceTask.getPlannedStartTime());
			newTask.setPlannedEndTime(produceTask.getPlannedEndTime());
			newTask.setPlannedWorksiteCode(produceTask.getPlannedWorksiteCode());
			newTask.setPlannedWorksiteName(produceTask.getPlannedWorksiteName());
			newTask.setPlannedWorkerCode(produceTask.getPlannedWorkerCode());
			newTask.setPlannedWorkerName(produceTask.getPlannedWorkerName());
			newTask.setPlannedDeviceCode(produceTask.getPlannedDeviceCode());
			newTask.setPlannedDeviceName(produceTask.getPlannedDeviceName());
			newTask.setPlannedResourceSlotNo(produceTask.getPlannedResourceSlotNo());
			newTask.setPlannedResourceGroupCode(produceTask.getPlannedResourceGroupCode());
			newTask.setPlannedResourceGroupName(produceTask.getPlannedResourceGroupName());
			newTask.setPlannedResourceGroupCapacity(produceTask.getPlannedResourceGroupCapacity());
			newTask.setPlannedResourceGroupSlotNo(produceTask.getPlannedResourceGroupSlotNo());
			newTask.setPlannedToolingCodes(produceTask.getPlannedToolingCodes());
			newTask.setPlannedToolingNames(produceTask.getPlannedToolingNames());
			newTask.setToolingAllocationSnapshot(produceTask.getToolingAllocationSnapshot());
			newTask.setToolingLifeUsageSnapshot(produceTask.getToolingLifeUsageSnapshot());
			newTask.setApsOperationSnapshot(produceTask.getApsOperationSnapshot());

			// 更正只移交原派工已冻结的工装份额，补派数量不能重新领取整道工序的预占。
			if (correctionSource != null) {
				newTask.setPlannedToolingCodes(correctionSource.getPlannedToolingCodes());
				newTask.setPlannedToolingNames(correctionSource.getPlannedToolingNames());
				newTask.setToolingAllocationSnapshot(correctionSource.getToolingAllocationSnapshot());
				newTask.setToolingLifeUsageSnapshot(correctionSource.getToolingLifeUsageSnapshot());
			}

			// 生成新的编码
			newTask.setCode(remoteSeqConfigService.create("mes_task_arrange").getData());
			newTask.setDispatcherCode(currentUser.getUsername());
			newTask.setDispatcherName(currentUser.getName());
			newTask.setDispatcherTime(LocalDateTime.now());
			newTask.setShiftCode(allocationLine == null ? dto.getShiftCode() : allocationLine.getShiftCode());
			newTask.setShiftName(allocationLine == null ? dto.getShiftName() : allocationLine.getShiftName());
			newTask.setStatus(MesProduceTaskStatusEnum.UN_RECEIVE.name());

			// 设置批次号
			newTask.setBatchNo(generator.generateBatchNumber(mainTask.getCode(), newTask.getShiftCode()));

			// 父单已有明确车间时沿原单。跨车间工单按本行已核验的工位登记，
			// 多个备选站跨车间时保留未定，员工接收后以实际工位落定。
			var selectedSite = allowedWorksites.get(selectedWorksites.get(0));
			boolean sameWorkshop = selectedWorksites.stream().map(allowedWorksites::get)
					.allMatch(site -> Objects.equals(selectedSite.workshopCode(), site.workshopCode()));
			newTask.setWorkshopCode(mainTask.getWorkshopCode());
			newTask.setWorkshopName(mainTask.getWorkshopName());
			if (StrUtil.isBlank(mainTask.getWorkshopCode()) && sameWorkshop) {
				newTask.setWorkshopCode(selectedSite.workshopCode());
				newTask.setWorkshopName(selectedSite.workshopName());
			}
			newTask.setWrapRuleCode(mainTask.getWrapCode());
			newTask.setWrapCapacity(mainTask.getWrapCapacity());
			newTask.setWrapCode(null);
			newTask.setFactoryCode(mainTask.getFactoryCode());

			// 派工是生产执行策略的冻结边界；后续模板发布、退役均不得改变在制任务。
			executionTemplateService.freezeForDispatch(mainTask, newTask);
			// 执行策略冻结要求尚未出生；冻结完成后才确定真实ID供配额回调引用。
			newTask.setId(IdWorker.getId());

			produceTaskCodes.add(newTask.getProduceTaskCode());
			finalTaskArrangeList.add(newTask);
		}

		// 动态闭合区段不能只派绑定节点；全部冻结角色不齐时原永久组及本批派工一起回滚。
		executionTemplateService.validateDispatchBundle(finalTaskArrangeList);
		// 配额先落、实际派工后落；延迟约束提交核真实出生及命令全集，不能补到历史派工。
		if (beforeSave != null) {
			beforeSave.accept(List.copyOf(finalTaskArrangeList));
		} else if (correctionId != null) {
			allocationLedger.authorizeCorrection(correctionId, correctionSource, finalTaskArrangeList);
		}
		// 保存派工
		if (!this.saveBatch(finalTaskArrangeList)) {
			throw new CheckedException("实际派工未全部保存");
		}
		// 包装采用与真实派工同事务出生；后续主数据改版不能重算在制包装依据。
		for (MesTaskArrangeEntity arrange : finalTaskArrangeList) {
			packagingExecution.freezeForDispatch(mainTask, arrange);
		}
		// 新派工不改变原有在制/暂停/已接收父状态，仅首次待派节点进入待接收。
		for (String produceCode : new LinkedHashSet<>(produceTaskCodes)) {
			MesProduceTaskEntity original = produceTaskMap.get(produceCode);
			String target = Set.of("WAIT", "ISSUE", "CREATE").contains(original.getStatus())
					? MesProduceTaskStatusEnum.UN_RECEIVE.name() : original.getStatus();
			if (!Objects.equals(target, original.getStatus()) && !produceTaskService.update(
					new LambdaUpdateWrapper<MesProduceTaskEntity>()
							.eq(MesProduceTaskEntity::getTenantId, tenant)
							.eq(MesProduceTaskEntity::getFactoryCode, factory)
							.eq(MesProduceTaskEntity::getId, original.getId())
							.eq(MesProduceTaskEntity::getTaskCode, mainTask.getCode())
							.eq(MesProduceTaskEntity::getCode, produceCode)
							.eq(MesProduceTaskEntity::getStatus, original.getStatus())
							.set(MesProduceTaskEntity::getStatus, target))) {
				throw new CheckedException("派工工序状态已变化，整笔分配回滚");
			}
		}
		// 补派班次不能把已经开工的原工单退回已派工；终态及锁内旧状态必须仍然一致。
		if (!mesTaskService.update(new LambdaUpdateWrapper<MesTaskEntity>()
				.eq(MesTaskEntity::getTenantId, tenant).eq(MesTaskEntity::getFactoryCode, factory)
				.eq(MesTaskEntity::getId, mainTask.getId())
				.eq(MesTaskEntity::getCode, dto.getCode())
				.eq(MesTaskEntity::getStatus, mainTask.getStatus())
				.notIn(MesTaskEntity::getStatus, MesTaskStatusEnum.CLOSE.name(), MesTaskStatusEnum.FINISH.name())
				.set(MesTaskEntity::getStatus, MesTaskStatusEnum.PRODUCT.name().equals(mainTask.getStatus())
						? MesTaskStatusEnum.PRODUCT.name() : MesTaskStatusEnum.DISPATCH.name()))) {
			throw new CheckedException("派工工单状态未保存，整笔派工回滚");
		}
		return List.copyOf(finalTaskArrangeList);
	}


    @Override
    public IPage<MesTaskArrangeEntity> padPage(Page<MesTaskArrangeEntity> pageParam, MesTaskArrangeEntity query) {
        if (pageParam == null || query == null) {
            throw new CheckedException("现场任务查询条件不能为空");
        }
        IPage<MesTaskArrangeEntity> result = page(pageParam,
                padTaskQuery(query.getShiftCode(), query.getWorkshopCode(), query.getWorksiteCodes())
                .eq(StrUtil.isNotBlank(query.getStatus()), "status", query.getStatus()).orderByDesc("create_time"));
        batchReworkExecutionHold.mark(result.getRecords());
        return result;
    }

	@Override
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public MesTaskArrangeEntity observeScopedDetail(Long id) {
		MesTaskArrangeEntity row = readScopedArrange(id);
		batchReworkExecutionHold.mark(List.of(row));
		return row;
	}

	/** 通过实际工厂权限及准确派工ID定位，不依赖调用方所见工厂或派工编码。 */
	private MesTaskArrangeEntity readScopedArrange(Long id) {
		if (id == null || id <= 0) {
			throw new CheckedException("请选择有效的实际派工");
		}
		String factory = actualFactoryAccess.require("read");
		MesTaskArrangeEntity row = baseMapper.selectOne(new LambdaQueryWrapper<MesTaskArrangeEntity>()
				.eq(MesTaskArrangeEntity::getId, id)
				.eq(MesTaskArrangeEntity::getTenantId, TenantContextHolder.getTenantId())
				.eq(MesTaskArrangeEntity::getFactoryCode, factory));
		if (row == null) {
			throw new CheckedException("当前租户工厂未找到实际派工");
		}
		return row;
	}

    private QueryWrapper<MesTaskArrangeEntity> padTaskQuery(String shiftCode, String workshopCode, String worksiteCode) {
        String factory = actualFactoryAccess.require("read");
        MomUser user = SecurityUtils.getUser();
        if (StrUtil.isBlank(shiftCode) || StrUtil.isBlank(workshopCode) || StrUtil.isBlank(worksiteCode)
                || user == null || StrUtil.isBlank(user.getUsername())) {
            throw new CheckedException("请先选择实际班次、车间和工位，再读取现场任务");
        }
        var query = new QueryWrapper<MesTaskArrangeEntity>()
                .eq("tenant_id", TenantContextHolder.getTenantId())
                .eq("factory_code", factory)
                .apply("{0} = ANY(string_to_array(worker_code, ','))", user.getUsername())
                .eq("shift_code", shiftCode)
                .apply("{0} = ANY(string_to_array(worksite_codes, ','))", worksiteCode)
                .and(bound -> bound.isNull("actual_worksite_code")
                        .or(blank -> blank.eq("actual_worksite_code", ""))
                        .or(actual -> actual.eq("actual_worksite_code", worksiteCode)));

        // 通常派工已登记车间，可只查本地账。仅当此员工在此班次、此站确有无车间的派工时
        // 才向 MDM 核实际站归属，避免把空车间当成可在任意车间领取。
        boolean hasUnassignedWorkshop = baseMapper.selectOne(query.clone().select("id")
                .and(scope -> scope.isNull("workshop_code").or().eq("workshop_code", ""))
                .last("LIMIT 1")) != null;
        if (hasUnassignedWorkshop && worksites.belongsToWorkshop(factory, workshopCode, worksiteCode)) {
            return query.and(scope -> scope.eq("workshop_code", workshopCode)
                    .or().isNull("workshop_code").or().eq("workshop_code", ""));
        }
        return query.eq("workshop_code", workshopCode);
    }

    /**
     * 根据工位查询状态
     *
     * @param worksiteCode
     * @return
     */
    @Override
    public List<MesTaskArrangeStatusDTO> queryStatusList(String worksiteCode, String shiftCode, String workshopCode) {
        List<MesTaskArrangeStatusDTO> resultList = new ArrayList<>();
        List<MesTaskArrangeEntity> allList = this.list(padTaskQuery(shiftCode, workshopCode, worksiteCode));
        resultList.add(new MesTaskArrangeStatusDTO("", (long) allList.size()));
        if (CollUtil.isNotEmpty(allList)) {
            // 待接收
            long unReceiveCount = allList.stream().filter(item -> MesProduceTaskStatusEnum.UN_RECEIVE.name().equals(item.getStatus())).count();
            resultList.add(new MesTaskArrangeStatusDTO(MesProduceTaskStatusEnum.UN_RECEIVE.name(), unReceiveCount));
            // 已接收
            long receiveCount = allList.stream().filter(item -> MesProduceTaskStatusEnum.RECEIVE.name().equals(item.getStatus())).count();
            resultList.add(new MesTaskArrangeStatusDTO(MesProduceTaskStatusEnum.RECEIVE.name(), receiveCount));
            // 生产中
            long productCount = allList.stream().filter(item -> MesProduceTaskStatusEnum.PRODUCT.name().equals(item.getStatus())).count();
            resultList.add(new MesTaskArrangeStatusDTO(MesProduceTaskStatusEnum.PRODUCT.name(), productCount));
            // 暂停中
            long pauseCount = allList.stream().filter(item -> MesProduceTaskStatusEnum.PAUSE.name().equals(item.getStatus())).count();
            resultList.add(new MesTaskArrangeStatusDTO(MesProduceTaskStatusEnum.PAUSE.name(), pauseCount));
            // 关闭
            long closeCount = allList.stream().filter(item -> MesProduceTaskStatusEnum.CLOSE.name().equals(item.getStatus())).count();
            resultList.add(new MesTaskArrangeStatusDTO(MesProduceTaskStatusEnum.CLOSE.name(), closeCount));
            // 已完成
            long finishCount = allList.stream().filter(item -> MesProduceTaskStatusEnum.FINISH.name().equals(item.getStatus())).count();
            resultList.add(new MesTaskArrangeStatusDTO(MesProduceTaskStatusEnum.FINISH.name(), finishCount));
        }
        return resultList;
    }

	/** {@inheritDoc} */
	@Override
	public MesArrangeTaskVO getCurrentTask(String shiftCode, String workshopCode, String worksiteCode) {
		return getCurrentTask(shiftCode, workshopCode, worksiteCode, null);
	}

	/**
	 * {@inheritDoc}
	 * 精确ID仍与实名/实际工厂/班次/车间/工站同时核对，不通过ID旁路扩大现场范围。
	 */
	@Override
	public MesArrangeTaskVO getCurrentTask(String shiftCode, String workshopCode, String worksiteCode,
			Long arrangeId) {
		if (arrangeId != null && arrangeId <= 0) {
			throw new CheckedException("请选择有效的精确派工身份");
		}
		QueryWrapper<MesTaskArrangeEntity> query = padTaskQuery(shiftCode, workshopCode, worksiteCode);
		String factory = FactoryContextHolder.getFactoryCode();
		MesArrangeTaskVO result = new MesArrangeTaskVO();
		List<MesTaskArrangeEntity> matches = this.list(query
				.eq(arrangeId != null, "id", arrangeId)
				.eq("actual_worksite_code", worksiteCode).isNotNull("start_time")
				.in("status", List.of(MesProduceTaskStatusEnum.PRODUCT.name(), MesProduceTaskStatusEnum.PAUSE.name()))
				.last("LIMIT 2"));
		if (matches.isEmpty()) {
			if (arrangeId != null) {
				throw new CheckedException("所选派工已不属于当前实名工站的在制任务，请重新选择");
			}
			return null;
		}
		if (matches.size() != 1) {
			throw new CheckedException("当前工厂/班次/车间/工位有多份实名在制派工，请先核对归属，禁止猜选任务");
		}
		MesTaskArrangeEntity arrange = matches.get(0);
		BeanUtil.copyProperties(arrange, result);
		result.setShiftNum(arrange.getNoticeNum());
		result.setDispatchCompleteNum(arrange.getCompleteNum());
		result.setDispatchUnPassNum(arrange.getUnPassNum());
		result.setDispatchQualityReleasedNum(arrange.getQualityReleasedNum());
		// PAD使用的对象模式和入口规则必须与报工主事务读取的同一派工快照一致。
		MesExecutionContractDTO contract = executionTemplateService.contract(arrange);
		result.setExecutionContract(contract);
		result.setReportMode(contract.getReportMode());
		MesTaskEntity task = mesTaskService.getOne(new LambdaQueryWrapper<MesTaskEntity>()
				.eq(MesTaskEntity::getTenantId, arrange.getTenantId())
				.eq(MesTaskEntity::getFactoryCode, factory)
				.eq(MesTaskEntity::getCode, arrange.getTaskCode()));
		if (task == null) {
			throw new CheckedException("当前派工所属工单不存在或不属于当前工厂，请核对来源");
		}
		result.setNoticeNum(task.getNoticeNum());
		result.setProcessCode(task.getProcessRouteCode());
		// 获取当前工序
		MesProduceTaskEntity currentProduceTask = produceTaskService.getOne(new LambdaQueryWrapper<MesProduceTaskEntity>()
				.eq(MesProduceTaskEntity::getTenantId, arrange.getTenantId())
				.eq(MesProduceTaskEntity::getFactoryCode, factory)
				.eq(MesProduceTaskEntity::getTaskCode, arrange.getTaskCode())
				.eq(MesProduceTaskEntity::getCode, arrange.getProduceTaskCode()));
		if (currentProduceTask == null) {
			throw new CheckedException("当前派工所属工序任务不存在或归属不一致，请核对来源");
		}
		MesFrozenExecutionGraph.assertArrangement(currentProduceTask, arrange);
		contract.setWholeFinalOutput(MesFinalOutputQuantity.wholeRequired(task, currentProduceTask.getLastRoute(), arrange.getLastRoute()));
		result.setWorksiteTypes(MesWorksiteTriggerProjection.forExecution(currentProduceTask, arrange).name());
		result.setCompleteNum(currentProduceTask.getCompleteNum());
		// 累计完成用于展示前序产出，前序可用量另扣未放行和本节点已占用数量。
		List<MesProduceTaskEntity> predecessorTasks = frozenGraph(currentProduceTask).predecessors(currentProduceTask);
		result.setLastPassNum(MesOperationProgress.minimumKnownCompleted(predecessorTasks));
		var reportMode = ReportModeEnum.fromCodes(contract.getReportMode(), arrange.getRouteType());
		BigDecimal available = outsourceReportInput.combinedAvailable(arrange, reportMode, currentProduceTask, predecessorTasks);
		if (available != null) {
			result.setPredecessorAvailableQuantity(available.stripTrailingZeros().toPlainString());
		}
		result.setArrangeCode(arrange.getCode());

		return result;
	}

	/** {@inheritDoc} */
	@Override
	public IPage<MesRunningDispatchVO> runningCandidates(Page<MesTaskArrangeEntity> page,
			String shiftCode, String workshopCode, String worksiteCode, String keyword) {
		if (page == null || page.getCurrent() < 1 || page.getSize() < 1 || page.getSize() > 100) {
			throw new CheckedException("在制派工每页限1至100条");
		}
		String search = StrUtil.trimToNull(keyword);
		if (search != null && search.length() > 100) {
			throw new CheckedException("工单或派工号搜索长度不能超过100字");
		}
		QueryWrapper<MesTaskArrangeEntity> query = padTaskQuery(shiftCode, workshopCode, worksiteCode)
				.select("id", "code", "task_code", "produce_task_code", "mat_code", "mat_name", "route_name",
						"notice_num", "complete_num", "shift_code", "shift_name", "actual_worksite_code",
						"status", "tenant_id", "factory_code")
				.eq("actual_worksite_code", worksiteCode).isNotNull("start_time")
				.in("status", List.of(MesProduceTaskStatusEnum.PRODUCT.name(), MesProduceTaskStatusEnum.PAUSE.name()));
		if (search != null) {
			query.and(item -> item.like("task_code", search).or().like("code", search));
		}
		return page(page, query.orderByDesc("start_time").orderByDesc("id")).convert(row ->
				new MesRunningDispatchVO().setId(row.getId().toString()).setCode(row.getCode())
						.setTaskCode(row.getTaskCode()).setProduceTaskCode(row.getProduceTaskCode())
						.setMatCode(row.getMatCode()).setMatName(row.getMatName()).setRouteName(row.getRouteName())
						.setNoticeNum(row.getNoticeNum() == null ? null : row.getNoticeNum().toPlainString())
						.setCompleteNum(row.getCompleteNum() == null ? null : row.getCompleteNum().toPlainString())
						.setShiftCode(row.getShiftCode()).setShiftName(row.getShiftName())
						.setActualWorksiteCode(row.getActualWorksiteCode()).setStatus(row.getStatus())
						.setTenantId(row.getTenantId().toString()).setFactoryCode(row.getFactoryCode()));
	}

    /** 仅查看当前作业者的派工。设备管理入口另按工站查看同班各作业者。 */
    @Override
    public MesArrangeDeviceVO getCurrentDevice(String shiftCode, String workshopCode, String worksiteCode) {
        MomUser user = SecurityUtils.getUser();
        if (user == null || StrUtil.isBlank(user.getUsername())) {
            throw new CheckedException("请先登录再查询工站设备");
        }
        return stationDevice(shiftCode, workshopCode, worksiteCode, user.getUsername(), null);
    }

    /** {@inheritDoc} */
    @Override
    public MesArrangeDeviceVO getRunningDevice(String shiftCode, String workshopCode, String worksiteCode, Long arrangeId) {
        return stationDevice(shiftCode, workshopCode, worksiteCode, null, arrangeId);
    }

    /** 实际接收站是设备归属依据。同站多份派工时，仅对作业员选中的派工查询设备和模具。 */
    private MesArrangeDeviceVO stationDevice(String shift, String workshop, String site, String worker, Long selectedId) {
        String factory = actualFactoryAccess.require("read");
        if (StrUtil.hasBlank(shift, workshop, site)) {
            throw new CheckedException("请选择班次、车间和实际工位后查询设备");
        }
        var rows = list(new QueryWrapper<MesTaskArrangeEntity>()
                .select("id", "tenant_id", "factory_code", "code", "task_code", "produce_task_code",
                        "planned_device_code", "planned_device_name")
                .eq("tenant_id", TenantContextHolder.getTenantId()).eq("factory_code", factory)
                .eq("workshop_code", workshop).eq("shift_code", shift).eq("actual_worksite_code", site)
                .apply(worker != null, "{0} = ANY(string_to_array(worker_code, ','))", worker)
                .in("status", STATION_DEVICE_STATES)
                .orderByAsc("code", "id"));
        MesTaskArrangeEntity selected = null;
        if (selectedId != null) {
            selected = rows.stream().filter(row -> selectedId.equals(row.getId())).findFirst()
                    .orElseThrow(() -> new CheckedException("原派工已不在本班次工位，请重新选择"));
        } else if (rows.size() == 1) {
            selected = rows.get(0);
        } else if (rows.isEmpty()) {
            return null;
        }
        var result = selected == null ? new MesArrangeDeviceVO() : buildArrangeDevice(selected, site);
        result.setCandidates(rows.stream().map(row -> new MesArrangeDeviceVO.Candidate(
                row.getId().toString(), row.getCode(), row.getPlannedDeviceCode())).toList());
        return result;
    }

    /** 设备和已绑定模具均沿所选派工的租户、工厂以及已接收工位读取。 */
    private MesArrangeDeviceVO buildArrangeDevice(MesTaskArrangeEntity arrange, String worksiteCode) {
        MesArrangeDeviceVO result = new MesArrangeDeviceVO();
        result.setArrangeId(arrange.getId().toString());
        result.setTaskCode(arrange.getTaskCode());
        result.setProduceTaskCode(arrange.getProduceTaskCode());
        result.setArrangeCode(arrange.getCode());
        result.setDeviceCode(arrange.getPlannedDeviceCode());
        result.setDeviceName(arrange.getPlannedDeviceName());
        if (StrUtil.isBlank(arrange.getPlannedDeviceCode())) {
            return result;
        }
        MdmDeviceEntity query = new MdmDeviceEntity();
        query.setTenantId(arrange.getTenantId());
        query.setFactoryCode(arrange.getFactoryCode());
        query.setDeviceCode(arrange.getPlannedDeviceCode());
        R<MdmDeviceEntity> response = deviceService.getDetails(query);
        if (response == null || response.getCode() != 0 || response.getData() == null) {
            throw new CheckedException("无法读取APS锁定设备[" + arrange.getPlannedDeviceCode() + "]的实时状态");
        }
        MdmDeviceEntity device = response.getData();
        if (!Objects.equals(arrange.getTenantId(), device.getTenantId())
                || !Objects.equals(arrange.getFactoryCode(), device.getFactoryCode())
                || !Objects.equals(arrange.getPlannedDeviceCode(), device.getDeviceCode())) {
            throw new CheckedException("设备资料与所选派工的工厂或编码不一致");
        }
        result.setDeviceName(device.getDeviceName());
        result.setDeviceUsable(device.getDeviceUsable());
        result.setDeviceStatus(Boolean.TRUE.equals(device.getStatus()) ? 1 : 0);
        result.setDeviceState(device.getDeviceState());
        result.setDeviceClassCode(device.getClassCode());
        result.setDeviceClassName(device.getClassName());
        result.setDeviceLocation(device.getLocation());
        result.setDeviceId(device.getId());
        R<List<com.kitex.mom.tpm.entity.TpmDeviceMoldRelaEntity>> relationResponse =
                remoteTpmDeviceService.getListByDeviceCode(device.getDeviceCode());
        if (relationResponse == null || relationResponse.getCode() != 0 || relationResponse.getData() == null) {
            throw new CheckedException("无法读取当前设备的模具关系，请重新查询");
        }
        List<String> moldCodes = relationResponse.getData().stream()
                .map(com.kitex.mom.tpm.entity.TpmDeviceMoldRelaEntity::getMoldCode)
                .distinct().toList();
        result.setDeviceMoldRela(moldCodes.isEmpty() ? "0" : "1");
        if (!moldCodes.isEmpty()) {
            var molds = deviceService.scopedListByCodes(moldCodes);
            if (molds == null || molds.getCode() != 0 || molds.getData() == null
                    || molds.getData().size() != moldCodes.size()) {
                throw new CheckedException("当前工厂的设备模具关系与模具档案不完整，请核对");
            }
            result.setMoldList(molds.getData().stream().map(item -> new MesUsableMoldDTO()
                    .setMoldCode(item.getDeviceCode()).setMoldName(item.getDeviceName())).toList());
        }
        MesWorksiteMoldEntity bind = worksiteMoldService.getOne(new LambdaQueryWrapper<MesWorksiteMoldEntity>()
                .eq(MesWorksiteMoldEntity::getTenantId, arrange.getTenantId())
                .eq(MesWorksiteMoldEntity::getFactoryCode, arrange.getFactoryCode())
                .eq(MesWorksiteMoldEntity::getWorksiteCode, worksiteCode)
                .eq(MesWorksiteMoldEntity::getDeviceCode, device.getDeviceCode()));
        if (bind != null) {
            result.setModelCode(bind.getMoldCode());
            result.setModelName(bind.getMoldName());
        }
        return result;
    }

    @Override
    @Transactional(readOnly = true)
    public List<MdmBomChildListDTO> getBomList(String code) {
        String factory = actualFactoryAccess.require("read");
        MesTaskArrangeEntity arrange = this.getOne(new LambdaQueryWrapper<MesTaskArrangeEntity>()
                .eq(MesTaskArrangeEntity::getTenantId, TenantContextHolder.getTenantId())
                .eq(MesTaskArrangeEntity::getFactoryCode, factory)
                .eq(MesTaskArrangeEntity::getCode, code));
        if (arrange == null) {
            return List.of();
        }
        return frozenBomForTask(arrange.getTaskCode(), factory);
    }

    @Override
    @Transactional(readOnly = true)
    public List<MdmBomChildListDTO> getBomListByTaskCode(String code) {
        return frozenBomForTask(code, actualFactoryAccess.require("read"));
    }

    private List<MdmBomChildListDTO> frozenBomForTask(String code, String factory) {
        Long tenant = TenantContextHolder.getTenantId();
        MesTaskEntity task = mesTaskService.getOne(new LambdaQueryWrapper<MesTaskEntity>()
                .eq(MesTaskEntity::getTenantId, tenant)
                .eq(MesTaskEntity::getFactoryCode, factory)
                .eq(MesTaskEntity::getCode, code));
        if (task == null) {
            throw new CheckedException("当前工厂的工单不存在，无法读取冻结BOM");
        }
        List<MesWarehouseFeedEntity> feedList = feedService.list(new LambdaQueryWrapper<MesWarehouseFeedEntity>()
                .eq(MesWarehouseFeedEntity::getTenantId, tenant)
                .eq(MesWarehouseFeedEntity::getFactoryCode, factory)
                .eq(MesWarehouseFeedEntity::getTaskCode, code));
        return MesFrozenBomProjection.project(task.getBomSnapshot(), task.getNoticeNum(), feedList);
    }

    /**
     * 暂停
     *
     * @param id
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void pause(Long id) {
        MesTaskArrangeEntity task = lockedForStateChange(id);
        terminalExecutionGuard.assertUnoccupied(task);
        assertAssignedWorker(task);
        pauseArrange(task, "MANUAL_PAUSE");
    }

    /**
     * 移动原号人工暂停；安全控制暂停继续走独立入口，不受未决占用阻挡。
     */
    @Override
    @org.springframework.security.access.prepost.PreAuthorize("@pms.hasPermission('mesProduceTask:pause')")
    @Transactional(rollbackFor = Exception.class)
    public TpmDevicePauseReceipt pauseFromTerminal(Long id, String requestId) {
        MesTaskArrangeEntity task = lockedForStateChange(id);
        terminalExecutionGuard.assertUnoccupied(task);
        assertAssignedWorker(task);
        return pauseArrange(task, "MOBILE_MANUAL_PAUSE", requestId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void pauseByAndon(String arrangeCode) {
        pauseByAndon(arrangeCode, java.util.UUID.randomUUID().toString());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public TpmDevicePauseReceipt pauseByAndon(String arrangeCode, String requestId) {
        return pauseByControl(arrangeCode, requestId, "安灯联动暂停必须关联派工单", "ANDON_PAUSE");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public TpmDevicePauseReceipt pauseByChangePoint(String arrangeCode, String requestId) {
        return pauseByControl(arrangeCode, requestId, "变化点联动暂停必须关联派工单", "CHANGE_POINT_PAUSE");
    }

    private TpmDevicePauseReceipt pauseByControl(String arrangeCode, String requestId,
                                                 String missingMessage, String pauseReason) {
        if (StrUtil.isBlank(arrangeCode)) {
            throw new CheckedException(missingMessage);
        }
        MesTaskArrangeEntity before = executionTaskLock.arrange(arrangeCode);
        MesTaskArrangeEntity task = this.getOne(new LambdaQueryWrapper<MesTaskArrangeEntity>()
                .eq(MesTaskArrangeEntity::getId, before.getId())
                .eq(MesTaskArrangeEntity::getTenantId, before.getTenantId())
                .eq(MesTaskArrangeEntity::getFactoryCode, before.getFactoryCode())
                .last("FOR UPDATE"));
        executionTaskLock.assertArrange(before, task);
        if (MesProduceTaskStatusEnum.PAUSE.name().equals(task.getStatus())) {
            return null;
        }
        return pauseArrange(task, pauseReason, requestId);
    }

    private void pauseArrange(MesTaskArrangeEntity task, String pauseReason) {
        pauseArrange(task, pauseReason, java.util.UUID.randomUUID().toString());
    }

    private TpmDevicePauseReceipt pauseArrange(MesTaskArrangeEntity task, String pauseReason, String requestId) {
        if (requestId == null || !requestId.matches("[A-Za-z0-9_-]{16,64}"))
            throw new CheckedException("暂停尝试请求号无效");
        TpmDevicePauseReceipt receipt = null;
        if (com.kitex.common.data.tenant.TenantContextHolder.getTenantId() == null
                || com.kitex.common.data.tenant.TenantContextHolder.getTenantSkip()
                || Boolean.TRUE.equals(com.kitex.common.data.orgFilter.FactoryContextHolder.getFactorySkip())
                || StrUtil.isBlank(task.getFactoryCode())
                || !Objects.equals(task.getTenantId(), com.kitex.common.data.tenant.TenantContextHolder.getTenantId())
                || !Objects.equals(task.getFactoryCode(), com.kitex.common.data.orgFilter.FactoryContextHolder.getFactoryCode())) {
            throw new CheckedException("暂停须在派工的实际租户/工厂内执行，不允许跳过隔离");
        }
        if (!MesProduceTaskStatusEnum.PRODUCT.name().equals(task.getStatus())) {
            throw new CheckedException("只有生产中的任务可以暂停");
        }
        if (StrUtil.isNotBlank(task.getPlannedDeviceCode())) {
            long otherRunning = this.count(new LambdaQueryWrapper<MesTaskArrangeEntity>()
                    .ne(MesTaskArrangeEntity::getId, task.getId())
                    .eq(MesTaskArrangeEntity::getFactoryCode, task.getFactoryCode())
                    .eq(MesTaskArrangeEntity::getPlannedDeviceCode, task.getPlannedDeviceCode())
                    .eq(MesTaskArrangeEntity::getStatus, MesProduceTaskStatusEnum.PRODUCT.name()));
            if (otherRunning == 0) {
                String worksite = task.getActualWorksiteCode();
                if (StrUtil.isBlank(worksite)) {
                    var configured = splitCsv(task.getWorksiteCodes()).stream().distinct().toList();
                    if (configured.size() != 1)
                        throw new CheckedException("暂停设备缺少唯一实际工位，不能取多个候选中的第一项");
                    worksite = configured.get(0);
                }
                var pauseBindings = worksiteMoldService.list(
                        new LambdaQueryWrapper<MesWorksiteMoldEntity>()
                                .eq(MesWorksiteMoldEntity::getWorksiteCode, worksite)
                                .eq(MesWorksiteMoldEntity::getFactoryCode, task.getFactoryCode())
                                .eq(MesWorksiteMoldEntity::getDeviceCode, task.getPlannedDeviceCode()).last("LIMIT 2"));
                if (pauseBindings.size() > 1) throw new CheckedException("工位设备模具绑定重复，禁止猜测暂停对象");
                MesWorksiteMoldEntity bind = pauseBindings.isEmpty() ? null : pauseBindings.get(0);
                TpmDevicePauseCommand command = new TpmDevicePauseCommand();
                command.setRequestId(requestId);
                command.setDeviceCode(task.getPlannedDeviceCode());
                command.setMoldCode(bind == null ? null : bind.getMoldCode());
                command.setReason(pauseReason + "；派工ID=" + task.getId() + "；只转换业务状态，不代表PLC停机");
                terminalExecutionGuard.beforeProductionRemoteWrite();
                var pauseResult = remoteTpmDeviceService.devicePauseReceipt(command);
                receipt = pauseResult == null ? null : pauseResult.getData();
                if (pauseResult == null || !pauseResult.isOk() || receipt == null || StrUtil.isBlank(receipt.getId())
                        || !Objects.equals(requestId, receipt.getRequestId())
                        || !"PAUSE".equals(receipt.getAction())
                        || !Objects.equals(task.getTenantId(), receipt.getTenantId()) || !Objects.equals(task.getFactoryCode(), receipt.getFactoryCode())
                        || !Objects.equals(task.getPlannedDeviceCode(), receipt.getDeviceCode())
                        || !Objects.equals(StrUtil.trimToNull(command.getMoldCode()), receipt.getMoldCode())
                        || SecurityUtils.getUser() == null || !Objects.equals(SecurityUtils.getUser().getId(), receipt.getOperatorId())
                        || StrUtil.isBlank(receipt.getEvidenceJson())) {
                    throw new CheckedException("任务暂停没有取得匹配的TPM/MDM状态回执；结果不明须按尝试号核对");
                }
            }
        }
        LocalDateTime pauseTime = LocalDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        closeExecutionSegment(task, pauseReason, "CLOSED", pauseTime);
        workpieceTimeService.pauseForArrange(task, pauseTime, pauseReason);
        task.setStatus(MesProduceTaskStatusEnum.PAUSE.name());
        if (!this.updateById(task)) throw new CheckedException("派工暂停状态保存失败，须核对远端回执后重试");
        MesProduceTaskEntity produceTask = produceTaskService.getOne(
                new LambdaQueryWrapper<MesProduceTaskEntity>()
                        .eq(MesProduceTaskEntity::getCode, task.getProduceTaskCode())
                        .eq(MesProduceTaskEntity::getFactoryCode, task.getFactoryCode()).last("FOR UPDATE"), false);
        if (produceTask == null || !Set.of(MesProduceTaskStatusEnum.PRODUCT.name(),
                MesProduceTaskStatusEnum.PAUSE.name()).contains(produceTask.getStatus())) {
            throw new CheckedException("工序任务与派工生产状态不一致，暂停结果不确定，须按尝试号核对");
        }
        long otherRunningArranges = this.count(new LambdaQueryWrapper<MesTaskArrangeEntity>()
                .ne(MesTaskArrangeEntity::getId, task.getId())
                .eq(MesTaskArrangeEntity::getProduceTaskCode, task.getProduceTaskCode())
                .eq(MesTaskArrangeEntity::getFactoryCode, task.getFactoryCode())
                .eq(MesTaskArrangeEntity::getStatus, MesProduceTaskStatusEnum.PRODUCT.name()));
        produceTask.setStatus(otherRunningArranges == 0
                ? MesProduceTaskStatusEnum.PAUSE.name() : MesProduceTaskStatusEnum.PRODUCT.name());
        if (!produceTaskService.updateById(produceTask)) {
            throw new CheckedException("工序任务暂停状态保存失败，须按尝试号核对远端回执");
        }
        return receipt;
    }

    /**
     * 按冻结APS完整集合领用工装，重新验证实时工艺能力；整组本地事实必须全部成功。
     * 同一派工已有CHECKED_IN/IN_USE记录时不新增，未使用且已释放的工装可重新领用。
     *
     * @param dto 实际派工主键与完整扫码工装集合
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void checkInToolings(MesToolingCheckInDTO dto) {
        if (dto == null || dto.getArrangeId() == null) {
            throw new CheckedException("派工任务不能为空");
        }
        MesTaskArrangeEntity task = lockArrangeForStateChange(dto.getArrangeId());
        terminalExecutionGuard.assertUnoccupied(task);
        assertAssignedWorker(task);
        verifyBatchToolingCheckIn(task);
        var toolingScope = pieceReworkTooling.scope(task);
        pieceReworkTooling.assertExpected(toolingScope, dto.getCompletionVersion());
        if (!toolingCheckInState(task, toolingScope)) {
            throw new CheckedException("只有待接收、已接收或暂停任务可以领用工装");
        }
        if (toolingScope.successor() && !permissionService.hasPermission("mesProduceTask:start")) {
            throw new CheckedException("本轮工装领用需要派工开工权限");
        }
        LinkedHashSet<String> planned = new LinkedHashSet<>(splitCsv(task.getPlannedToolingCodes()));
        LinkedHashSet<String> scanned = Optional.ofNullable(dto.getToolingCodes()).orElse(List.of()).stream()
                .filter(StrUtil::isNotBlank).map(String::trim)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        if (!planned.equals(scanned)) {
            throw new CheckedException("扫码工装必须与APS锁定工装完全一致，计划["
                    + String.join(",", planned) + "]，实扫[" + String.join(",", scanned) + "]");
        }
        if (planned.isEmpty()) {
            return;
        }
        MesProduceTaskEntity produceTask = frozenParent(task);
        if (produceTask == null || StrUtil.isBlank(produceTask.getProcessRouteCode())) {
            throw new CheckedException("工序任务缺少工艺路线，无法复核工装");
        }
        if (toolingScope.successor()) {
            requireExecutionSite(mainTaskForArrange(task), produceTask, task, task.getActualWorksiteCode());
            pieceReworkTooling.verifyFixedForCheckIn(produceTask, task, toolingScope);
        }
        LocalDateTime checkStart = LocalDateTime.now();
        LocalDateTime checkEnd = task.getPlannedEndTime() != null && task.getPlannedEndTime().isAfter(checkStart)
                ? task.getPlannedEndTime() : checkStart.plusMinutes(1);
        MdmToolingAvailabilityQueryDTO query = new MdmToolingAvailabilityQueryDTO();
        query.setRouteCodes(List.of(produceTask.getProcessRouteCode()));
        query.setProcessCodes(List.of(task.getRouteCode()));
        if (StrUtil.isNotBlank(produceTask.getSourceRouteNodeCode())) {
            query.setRouteNodeCodes(List.of(produceTask.getSourceRouteNodeCode()));
        }
        query.setToolingCodes(new ArrayList<>(planned));
        query.setStartTime(checkStart);
        query.setEndTime(checkEnd);
        R<List<MdmToolingCandidateDTO>> response = remoteMdmToolingService.availability(query);
        List<MdmToolingCandidateDTO> candidates = response == null ? null : response.getData();
        if (response == null || !response.isOk() || CollUtil.isEmpty(candidates)) {
            throw new CheckedException("未取得工装实时能力数据，禁止领用");
        }
        // 不能把另一次同名工序的候选当作本次领用资格；旧无节点目录也必须唯一。
        Set<String> candidateNodes = new HashSet<>();
        for (MdmToolingCandidateDTO candidate : candidates) {
            var requirement = candidate == null ? null : candidate.getRequirementSnapshot();
            if (candidate == null || requirement == null || requirement.getId() == null
                    || !Objects.equals(produceTask.getProcessRouteCode(), candidate.getRouteCode())
                    || !Objects.equals(produceTask.getRouteCode(), candidate.getProcessCode())
                    || !Objects.equals(candidate.getRequirementId(), requirement.getId())
                    || !Objects.equals(task.getTenantId(), requirement.getTenantId())
                    || !Objects.equals(task.getFactoryCode(), requirement.getFactoryCode())
                    || !Objects.equals(candidate.getRouteCode(), requirement.getRouteCode())
                    || !Objects.equals(candidate.getProcessCode(), requirement.getProcessCode())
                    || !Objects.equals(candidate.getRouteNodeCode(), requirement.getRouteNodeCode())
                    || StrUtil.isNotBlank(produceTask.getSourceRouteNodeCode())
                    && !Objects.equals(produceTask.getSourceRouteNodeCode(), candidate.getRouteNodeCode())) {
                throw new CheckedException("工装候选与原实际工序的组织、路线或节点不一致");
            }
            candidateNodes.add(candidate.getRouteNodeCode());
        }
        if (candidateNodes.size() != 1) {
            throw new CheckedException("旧工装主工序不能唯一对应节点，禁止猜选");
        }
        if (toolingScope.successor()) {
            candidates = MesDispatchToolingBudget.matchFrozenCandidates(produceTask, candidates);
        }
        Map<String, BigDecimal> lifeUsage = pieceReworkTooling.expectedUsage(produceTask, task, toolingScope);
        if (!lifeUsage.keySet().equals(planned)) {
            throw new CheckedException("APS预占寿命与派工计划工装不一致，请核对原排程");
        }
        Map<String, BigDecimal> requiredLife = !toolingScope.successor() && MesDispatchToolingBudget.hasShare(task)
                ? splitToolingSettlement.checkInUsage(produceTask, task, lifeUsage, candidates) : lifeUsage;
        Map<Long, List<MdmToolingCandidateDTO>> byRequirement = candidates.stream()
                .collect(Collectors.groupingBy(MdmToolingCandidateDTO::getRequirementId));
        Map<String, MdmToolingCandidateDTO> selectedCandidates = new HashMap<>();
        for (var items : byRequirement.values()) {
            var requirement = items.get(0).getRequirementSnapshot();
            Set<String> qualified = new HashSet<>();
            for (var candidate : items) {
                String code = candidate.getToolingCode();
                if (!planned.contains(code) || !Boolean.TRUE.equals(candidate.getQualified())) {
                    continue;
                }
                if (candidate.getRemainingLife() != null
                        && candidate.getRemainingLife().compareTo(requiredLife.get(code)) < 0) {
                    throw new CheckedException("工装[" + code + "]剩余寿命" + candidate.getRemainingLife()
                            + "，低于本次需保障的工装用量" + requiredLife.get(code));
                }
                if (Boolean.TRUE.equals(requirement.getDeviceCompatibilityRequired())
                        && (StrUtil.isBlank(task.getPlannedDeviceCode()) || candidate.getCompatibleDeviceCodes() == null
                        || !candidate.getCompatibleDeviceCodes().contains(task.getPlannedDeviceCode()))) {
                    continue;
                }
                boolean unavailable = Optional.ofNullable(candidate.getUnavailableWindows()).orElse(List.of()).stream()
                        .anyMatch(window -> window.getStartTime().isBefore(checkEnd) && window.getEndTime().isAfter(checkStart));
                if (!unavailable) {
                    qualified.add(code);
                    selectedCandidates.putIfAbsent(code, candidate);
                }
            }
            if (!Boolean.FALSE.equals(requirement.getMandatory())
                    && qualified.size() < Optional.ofNullable(requirement.getRequiredQuantity()).orElse(1)) {
                throw new CheckedException("工装要求[" + requirement.getRequirementSeq() + "]可用工装数量不足");
            }
        }
        if (!selectedCandidates.keySet().equals(planned)) {
            throw new CheckedException("部分APS锁定工装已失效或不再满足工艺要求，禁止领用");
        }
        Map<String, String> names = zipCsv(task.getPlannedToolingCodes(), task.getPlannedToolingNames());
        MomUser currentUser = SecurityUtils.getUser();
        for (String toolingCode : planned) {
            MesToolingExecutionEntity execution = toolingExecutionMapper.selectOne(
                    pieceReworkTooling.current(task, toolingScope)
                            .eq(MesToolingExecutionEntity::getToolingCode, toolingCode));
            if (execution == null) {
                MdmToolingCandidateDTO candidate = selectedCandidates.get(toolingCode);
                execution = new MesToolingExecutionEntity();
                execution.setTenantId(task.getTenantId());
                execution.setFactoryCode(task.getFactoryCode());
                execution.setArrangeCode(task.getCode());
                execution.setProduceTaskCode(task.getProduceTaskCode());
                execution.setTaskCode(task.getTaskCode());
                execution.setToolingCode(toolingCode);
                execution.setToolingName(names.getOrDefault(toolingCode, candidate.getToolingName()));
                execution.setToolingType(candidate.getToolingType());
                execution.setStatus("CHECKED_IN");
                if (toolingScope.successor()) {
                    execution.setCompletionVersion(toolingScope.version());
                }
                execution.setPlannedLifeUsage(lifeUsage.get(toolingCode));
                execution.setCheckInWorkerCode(currentUser.getUsername());
                execution.setCheckInWorkerName(currentUser.getName());
                execution.setCheckInTime(LocalDateTime.now());
                if (toolingExecutionMapper.insert(execution) != 1) {
                    throw new CheckedException("工装领用事实保存失败，完整集合已本地回滚");
                }
            } else if (!toolingScope.successor() && "RELEASED".equals(execution.getStatus()) && execution.getActualLifeUsage() == null
                    && StrUtil.isBlank(execution.getLifeConsumptionRequestId())) {
                // 显式置空旧使用/释放时间，不能由updateById的忽略null策略保留旧事实。
                int updated = toolingExecutionMapper.update(null, new LambdaUpdateWrapper<MesToolingExecutionEntity>()
                        .eq(MesToolingExecutionEntity::getId, execution.getId())
                        .eq(MesToolingExecutionEntity::getTenantId, task.getTenantId())
                        .eq(MesToolingExecutionEntity::getFactoryCode, task.getFactoryCode())
                        .eq(toolingScope.installed(), MesToolingExecutionEntity::getCompletionVersion, toolingScope.version())
                        .eq(MesToolingExecutionEntity::getStatus, "RELEASED")
                        .set(MesToolingExecutionEntity::getStatus, "CHECKED_IN")
                        .set(MesToolingExecutionEntity::getCheckInWorkerCode, currentUser.getUsername())
                        .set(MesToolingExecutionEntity::getCheckInWorkerName, currentUser.getName())
                        .set(MesToolingExecutionEntity::getCheckInTime, LocalDateTime.now())
                        .set(MesToolingExecutionEntity::getStartTime, null)
                        .set(MesToolingExecutionEntity::getReleaseTime, null)
                        .set(MesToolingExecutionEntity::getPlannedLifeUsage, lifeUsage.get(toolingCode)));
                if (updated != 1) {
                    throw new CheckedException("工装重新领用事实保存失败，完整集合已本地回滚");
                }
            } else if (!Set.of("CHECKED_IN", "IN_USE").contains(execution.getStatus())) {
                throw new CheckedException("工装[" + toolingCode + "]已结算或执行记录异常，不能重复领用");
            } else if (execution.getPlannedLifeUsage() == null
                    || execution.getPlannedLifeUsage().compareTo(lifeUsage.get(toolingCode)) != 0) {
                throw new CheckedException("工装[" + toolingCode + "]原领用量与派工不符，请核对原记录");
            }
        }
    }

    @Override
    public List<MesToolingExecutionEntity> listToolingExecutions(Long arrangeId) {
        var task = toolingDetailArrange(arrangeId);
        var scope = pieceReworkTooling.scope(task);
        var rows = toolingExecutionMapper.selectList(pieceReworkTooling.current(task, scope)
                .orderByAsc(MesToolingExecutionEntity::getToolingCode));
        markFixedReconciliation(task, scope, rows);
        return rows;
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public MesToolingCheckInDTO.ExecutionScope toolingExecutionScope(Long arrangeId) {
        var task = toolingDetailArrange(arrangeId);
        var scope = pieceReworkTooling.scope(task);
        var rows = scope.installed() ? toolingExecutionMapper.attemptHistory(task.getTenantId(), task.getFactoryCode(),
                task.getTaskCode(), task.getProduceTaskCode(), task.getCode())
                : toolingExecutionMapper.selectList(pieceReworkTooling.current(task, scope)
                        .orderByAsc(MesToolingExecutionEntity::getToolingCode));
        if (!scope.installed()) {
            rows.forEach(row -> row.setCompletionVersion(0));
        }
        markFixedReconciliation(task, scope, rows);
        return new MesToolingCheckInDTO.ExecutionScope(scope.version(), task.getTenantId().toString(), task.getFactoryCode(),
                task.getId().toString(), task.getCode(), task.getStatus(), toolingCheckInState(task, scope)
                        && isAssignedWorker(task) && permissionService.hasPermission("mesProduceTask:start"), rows);
    }

    /** 原领用界面和轮次界面共享当前认证工厂的派工读取。 */
    private MesTaskArrangeEntity toolingDetailArrange(Long arrangeId) {
        String factory = actualFactoryAccess.require("read");
        MesTaskArrangeEntity task = arrangeId == null ? null : this.getOne(new LambdaQueryWrapper<MesTaskArrangeEntity>()
                .eq(MesTaskArrangeEntity::getTenantId, TenantContextHolder.getTenantId())
                .eq(MesTaskArrangeEntity::getFactoryCode, factory)
                .eq(MesTaskArrangeEntity::getId, arrangeId));
        if (task == null) {
            throw new CheckedException("当前工厂未找到派工任务");
        }
        return task;
    }

    /** 再次领用只在实际退回后的原暂停派工，复工后使用本轮已扫描的实物。 */
    private boolean toolingCheckInState(MesTaskArrangeEntity task, MesPieceReworkTooling.Scope scope) {
        return scope.successor() ? "PAUSE".equals(task.getStatus())
                : task.getStatus() != null && Set.of("UN_RECEIVE", "RECEIVE", "PAUSE").contains(task.getStatus());
    }

    /** 首轮的旧固定扣账可核回，历史和本轮复用指针仍可查询。 */
    private void markFixedReconciliation(MesTaskArrangeEntity task, MesPieceReworkTooling.Scope scope,
            List<MesToolingExecutionEntity> rows) {
        if (!scope.successor() && "FINISH".equals(task.getStatus()) && task.getStartTime() != null
                && rows.stream().anyMatch(row -> "RELEASED".equals(row.getStatus()) && row.getFixedChargeArrangeCode() == null)
                && isAssignedWorker(task) && permissionService.hasPermission("mesProduceTask:finish")) {
            // 工艺快照损坏仍可查看原流水。补核操作必须能从冻结工序辨认实际的固定计量实物。
            try {
                if (MesDispatchToolingBudget.hasShare(task)) {
                    var fixed = MesDispatchToolingBudget.fixedUsage(frozenParent(task));
                    rows.stream().filter(row -> fixed.containsKey(row.getToolingCode())
                                    && "RELEASED".equals(row.getStatus()) && row.getFixedChargeArrangeCode() == null)
                            .forEach(row -> row.setFixedReconciliationAvailable(true));
                }
            } catch (CheckedException exception) {
                log.warn("无法识别派工 " + task.getId() + " 的固定用量：" + exception.getMessage());
            }
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    @org.springframework.security.access.prepost.PreAuthorize("@pms.hasPermission('mesProduceTask:finish')")
    public void reconcileFixedTooling(Long arrangeId) {
        var task = lockedForStateChange(arrangeId);
        terminalExecutionGuard.assertUnoccupied(task);
        assertAssignedWorker(task);
        if (pieceReworkTooling.scope(task).successor()) {
            throw new CheckedException("本轮固定工装沿正式完工原号核账，请查看原扣减指针");
        }
        splitToolingSettlement.reconcileFinished(task);
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void receive(Long id, String worksiteCode) {
        receiveLocked(lockedForStateChange(id), worksiteCode, false);
    }

	@Override
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public MesBatchReworkStationDTO.View readBatchStationReceipt(Long id, String actionId) {
		MesTaskArrangeEntity arrange = readScopedArrange(id);
		return batchReworkStations.read(mainTaskForArrange(arrange), arrange, actionId);
	}

	@Override
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public MesBatchReworkStationDTO.View receiveBatchStation(Long id, String raw) {
		MesTaskArrangeEntity arrange = lockArrangeForStateChange(id);
		MesTaskEntity order = mainTaskForArrange(arrange);
		MesBatchReworkStationDTO.View prepared = batchReworkStations.begin(order, arrange, raw);
		if (prepared.state() == MesBatchReworkStationDTO.State.RECEIVED) {
			return prepared;
		}
		// 存在同事务的实物指派后，沿正常接收校验完成真实派工状态，不进入开工。
		receiveLocked(arrange, prepared.worksiteCode(), true);
		return batchReworkStations.finish(order, arrange, prepared);
	}

    /** 共用已锁派工的人员、工位、设备及工程条件；批返工另有同事务原件和状态守卫。 */
    private void receiveLocked(MesTaskArrangeEntity task, String worksiteCode, boolean preparedBatch) {
        terminalExecutionGuard.assertUnoccupied(task);
        if (!MesProduceTaskStatusEnum.UN_RECEIVE.name().equals(task.getStatus())) {
            throw new RuntimeException(MesProduceTaskStatusEnum.CLOSE.name().equals(task.getStatus())
                    ? "派工任务已关闭，必须重新派工，不能恢复原派工"
                    : "加工任务已被接收");
        }
        assertAssignedWorker(task);
        dispatchReturnService.assertExecutionAllowed(task);
        var order = mainTaskForArrange(task);
        var operation = frozenParent(task);
        var actualSite = requireExecutionSite(order, operation, task, worksiteCode);
        // 原件到站只转接保管责任，批返工的工装领用与寿命校验仍由受控开工核对。
        if (!preparedBatch) {
            assertToolingsCheckedIn(task, operation);
        }

        requireStationFree(task, worksiteCode, true);
        MesDeviceGateDecision deviceDecision = deviceGateService.check(
                MesDeviceGateStageEnum.RECEIVE, task, null, worksiteCode);
        if (!Boolean.TRUE.equals(deviceDecision.getAllowed())) {
            throw new CheckedException("设备运行门阻断接收：" + deviceDecision.getMessage());
        }
        // 接收沿用原工单冻结的模具要求；同主工序多次执行不能取首条，也不能改读今日工程配置。
        ProcessProcedureDTO progress = MesTaskUtils.getCurrentProcess(
                order.getProcessRouteSnapshot(), task.getRouteCode(), task.getSourceRouteNodeCode());

        List<ProcessProcedureDTO.ProcessProcedureMoldDTO> moldList = progress.getMdmProcessProcedureMoldList();
        if (CollUtil.isNotEmpty(moldList) && StrUtil.isNotEmpty(task.getPlannedDeviceCode())) {
            // 查询工作中心-设备-模具绑定表 拿到唯一的绑定模具
            MesWorksiteMoldEntity worksiteMold = worksiteMoldService.getOne(new LambdaQueryWrapper<MesWorksiteMoldEntity>()
                    .eq(MesWorksiteMoldEntity::getTenantId, task.getTenantId())
                    .eq(MesWorksiteMoldEntity::getFactoryCode, task.getFactoryCode())
                    .eq(MesWorksiteMoldEntity::getWorksiteCode, worksiteCode)
                    .eq(MesWorksiteMoldEntity::getDeviceCode, task.getPlannedDeviceCode()));
            List<String> moldCodeList = moldList.stream().map(ProcessProcedureDTO.ProcessProcedureMoldDTO::getMoldCode).toList();
            // 如果绑定的模具在moldList中 则不需要换模
            if (worksiteMold == null || !moldCodeList.contains(worksiteMold.getMoldCode())) {
                throw new RuntimeException("请进行换模后再次接收任务");
            }
        }

        // 同原工单事务锁内永久记录标准工时采用来源，保存失败须整体回滚接收。
        manualLaborChanges.freezeForReceive(task);
        planLaborStandards.freezeForReceive(task);
        boolean useStationWorkshop = StrUtil.isBlank(task.getWorkshopCode());
        task.setStatus(MesProduceTaskStatusEnum.RECEIVE.name());
        task.setActualWorksiteCode(worksiteCode);
        if (useStationWorkshop) {
            task.setWorkshopCode(actualSite.workshopCode());
            task.setWorkshopName(actualSite.workshopName());
        }
        if (preparedBatch) {
            finishBatchReceive(task, useStationWorkshop);
        } else if (!this.updateById(task)) {
            throw new CheckedException("派工接收事实保存失败");
        }
    }

	/** 受控批返工只写同一派工的接收状态、实际工位及必要的接收车间和审计字段。 */
	private void finishBatchReceive(MesTaskArrangeEntity task, boolean useStationWorkshop) {
		var update = new LambdaUpdateWrapper<MesTaskArrangeEntity>()
				.eq(MesTaskArrangeEntity::getTenantId, task.getTenantId())
				.eq(MesTaskArrangeEntity::getFactoryCode, task.getFactoryCode())
				.eq(MesTaskArrangeEntity::getId, task.getId())
				.eq(MesTaskArrangeEntity::getTaskCode, task.getTaskCode())
				.eq(MesTaskArrangeEntity::getProduceTaskCode, task.getProduceTaskCode())
				.eq(MesTaskArrangeEntity::getStatus, MesProduceTaskStatusEnum.UN_RECEIVE.name())
				.set(MesTaskArrangeEntity::getStatus, MesProduceTaskStatusEnum.RECEIVE.name())
				.set(MesTaskArrangeEntity::getActualWorksiteCode, task.getActualWorksiteCode())
				.set(useStationWorkshop, MesTaskArrangeEntity::getWorkshopCode, task.getWorkshopCode())
				.set(useStationWorkshop, MesTaskArrangeEntity::getWorkshopName, task.getWorkshopName())
				.set(MesTaskArrangeEntity::getUpdateBy, SecurityUtils.getUser().getUsername())
				.set(MesTaskArrangeEntity::getUpdateTime, LocalDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS));
		if (baseMapper.update(null, update) != 1) {
			throw new CheckedException("批返工派工状态已变化，到站接收未保存");
		}
	}

    /**
     * 任务开工
     *
     * @param id
     */
    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void start(Long id) {
        startInternal(id, null, null);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void startAtWorksite(Long id, String worksiteCode) {
        if (StrUtil.isBlank(worksiteCode)) {
            throw new CheckedException("请选择当前工站后开工");
        }
        startInternal(id, null, worksiteCode);
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void startWithMaterialSources(Long id, List<Long> feedIds) {
        if (feedIds == null || feedIds.isEmpty() || feedIds.size() > 100
                || feedIds.stream().anyMatch(value -> value == null || value <= 0)
                || new HashSet<>(feedIds).size() != feedIds.size()) {
            throw new CheckedException("开工绑定须提供1—100个不同的有效投料来源");
        }
        startInternal(id, List.copyOf(feedIds), null);
    }

    /** {@inheritDoc} */
    @Override
    public List<MesDispatchAllocationVO.Worksite> executionWorksites(MesTaskArrangeEntity arrange) {
        String selected = arrange.getActualWorksiteCode();
        if (!MesProduceTaskStatusEnum.UN_RECEIVE.name().equals(arrange.getStatus()) && StrUtil.isBlank(selected)) {
            return List.of();
        }
        return executionSites(mainTaskForArrange(arrange), frozenParent(arrange), arrange, StrUtil.trimToNull(selected));
    }

    /** 工装领用仅在批返工原员工已实际接收后办理，共用原有扫码、寿命和设备校验。 */
    private void verifyBatchToolingCheckIn(MesTaskArrangeEntity arrange) {
        if (batchReworkExecutionHold.reason(arrange) == null) {
            return;
        }
        MesTaskEntity order = mainTaskForArrange(arrange);
        MesBatchReworkStationDTO.View station = batchReworkStations.read(order, arrange, null);
        if (station == null || station.state() != MesBatchReworkStationDTO.State.RECEIVED
                || !MesProduceTaskStatusEnum.RECEIVE.name().equals(arrange.getStatus())
                || !permissionService.hasPermission("mesProduceTask:start")) {
            throw new CheckedException("批返工工装领用须由原派工员工在实际工位接收后，按原开工权限办理");
        }
        requireExecutionSite(order, frozenParent(arrange), arrange, station.worksiteCode());
    }

    /** 可选列表与提交共用派工车间约束；工位移至其他车间后须重新核定。 */
    private List<MesDispatchAllocationVO.Worksite> executionSites(MesTaskEntity order, MesProduceTaskEntity operation,
            MesTaskArrangeEntity arrange, String selected) {
        var sites = worksites.executionSites(order, operation, splitCsv(arrange.getWorksiteCodes()), selected);
        if (StrUtil.isBlank(arrange.getWorkshopCode())) {
            return sites;
        }
        return sites.stream().filter(site -> Objects.equals(arrange.getWorkshopCode(), site.workshopCode())).toList();
    }

    /** 接收、开工及复工只核原派工的实际站；返回同次核验的位置供接收登记车间。 */
    private MesDispatchAllocationVO.Worksite requireExecutionSite(MesTaskEntity order, MesProduceTaskEntity operation,
            MesTaskArrangeEntity arrange, String worksiteCode) {
        if (StrUtil.isBlank(worksiteCode)) {
            throw new CheckedException("缺少实际工位，请核对原派工接收记录");
        }
        var sites = executionSites(order, operation, arrange, worksiteCode);
        if (sites.size() != 1) {
            throw new CheckedException("工位【" + worksiteCode + "】当前不可执行，请核对原派工、工位启用状态和所属车间、产线");
        }
        return sites.get(0);
    }

    /** 在原派工及父工单锁内核对接收位置，位置失效时不会打开新工时段。 */
    private void startInternal(Long id, List<Long> selectedFeedIds, String expectedWorksite) {
        startLocked(lockedForStateChange(id), selectedFeedIds, expectedWorksite, null);
    }

	@Override
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public MesBatchReworkStartDTO.View readBatchStart(Long id, String actionId) {
		MesTaskArrangeEntity arrange = readScopedArrange(id);
		MesTaskEntity order = mainTaskForArrange(arrange);
		if (!MesBatchReworkPlanAuthority.owns(order)) {
			return null;
		}
		return batchReworkStarts.read(order, frozenParent(arrange), arrange, actionId);
	}

	@Override
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public MesBatchReworkStartDTO.View startBatch(Long id, String raw, boolean mobile) {
		MesTaskArrangeEntity arrange = lockArrangeForStateChange(id);
		MesTaskEntity order = mainTaskForArrange(arrange, true);
		MesProduceTaskEntity operation = frozenParent(arrange, true);
		MesBatchReworkStartDTO.View prepared = batchReworkStarts.begin(order, operation, arrange, raw, mobile);
		if (prepared.state() == MesBatchReworkStartDTO.State.STARTED) {
			return batchReworkStarts.outcome(prepared, arrange);
		}
		MesTaskExecutionSegmentEntity first = startLocked(arrange, null, prepared.worksiteCode(), prepared);
		return batchReworkStarts.finish(order, operation, arrange, first, prepared);
	}

    /** 共用实际开工检查和生产首段构造；批返工已有同事务原实物接收授权。 */
    private MesTaskExecutionSegmentEntity startLocked(MesTaskArrangeEntity task, List<Long> selectedFeedIds,
            String expectedWorksite, MesBatchReworkStartDTO.View preparedBatch) {
        terminalExecutionGuard.assertUnoccupied(task);
        if (!(task.getStatus().equals(MesProduceTaskStatusEnum.RECEIVE.name())
                || task.getStatus().equals(MesProduceTaskStatusEnum.PAUSE.name()))) {
            throw new RuntimeException("只有已接收、已暂停任务才能开工");
        }
        boolean resuming = MesProduceTaskStatusEnum.PAUSE.name().equals(task.getStatus());
        assertAssignedWorker(task);
        dispatchReturnService.assertExecutionAllowed(task);
        MesProduceTaskEntity produceTask = frozenParent(task, true);
        MesTaskEntity mainTask = mainTaskForArrange(task, true);
        if (preparedBatch != null && (resuming || task.getStartTime() != null || produceTask.getStartTime() != null
                || !MesProduceTaskStatusEnum.UN_RECEIVE.name().equals(produceTask.getStatus())
                || !MesTaskStatusEnum.DISPATCH.name().equals(mainTask.getStatus()))) {
            throw new CheckedException("批返工须从原工位接收和首次派工状态开工");
        }
        if (terminalParent(produceTask.getStatus()) || terminalParent(mainTask.getStatus())) {
            throw new CheckedException("父工序或工单已经关闭/完工，派工不能重新开工");
        }
        if (expectedWorksite != null && !expectedWorksite.equals(task.getActualWorksiteCode())) {
            throw new CheckedException("当前工站与派工实际接收工位不一致，请刷新工站任务");
        }
        requireExecutionSite(mainTask, produceTask, task, task.getActualWorksiteCode());
        startContractGuard.assertToolingBound(task);
        var toolingScope = pieceReworkTooling.scope(task);
        assertToolingsCheckedIn(task, produceTask, toolingScope);
        sopExecutionService.assertStartAllowed(task);
        andonProductionReleaseService.assertAllowed(task, "开工/复工");
        repairProductionReleaseService.assertAllowed(task, "开工/复工");
        assertPredecessorsFinished(task, produceTask, resuming);
        changePointHandleService.assertStartAllowed(task);

        startContractGuard.assertDeviceBound(task);
        MesDeviceGateDecision deviceDecision = deviceGateService.check(
                MesDeviceGateStageEnum.START, task, null, task.getActualWorksiteCode());
        if (!Boolean.TRUE.equals(deviceDecision.getAllowed())) {
            throw new CheckedException("设备运行门阻断开工：" + deviceDecision.getMessage());
        }

        requireStationFree(task, task.getActualWorksiteCode(), false);
        if (preparedBatch == null) {
            materialStartGate.assertStart(task, selectedFeedIds);
        } else {
            materialStartGate.assertBatchStart(task, preparedBatch.stationActionId());
        }

        task.setStatus(MesProduceTaskStatusEnum.PRODUCT.name());
        // 同一次开工的派工、工序和首段使用同一数据库微秒精度时刻，避免分别取now产生假缺口。
        LocalDateTime executionTime = LocalDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        LocalDateTime startDate = task.getStartTime();
        if (Objects.isNull(startDate)) {
            task.setStartTime(executionTime);
        }

        MesTaskExecutionSegmentEntity resumedSegment = openExecutionSegment(task, executionTime);
        if (resuming) {
            workpieceTimeService.resumeForArrange(task, executionTime);
        }

        toolingExecutionMapper.update(null, new LambdaUpdateWrapper<MesToolingExecutionEntity>()
                .eq(MesToolingExecutionEntity::getTenantId, task.getTenantId())
                .eq(MesToolingExecutionEntity::getFactoryCode, task.getFactoryCode())
                .eq(MesToolingExecutionEntity::getArrangeCode, task.getCode())
                .eq(toolingScope.installed(), MesToolingExecutionEntity::getCompletionVersion, toolingScope.version())
                .eq(MesToolingExecutionEntity::getStatus, "CHECKED_IN")
                .set(MesToolingExecutionEntity::getStatus, "IN_USE")
                .set(MesToolingExecutionEntity::getStartTime, toolingScope.successor()
                        ? resumedSegment.getStartTime() : task.getStartTime()));

        if (preparedBatch != null) {
            publishBatchStart(task, produceTask, mainTask, executionTime);
        } else {
            if (!this.updateById(task)) {
                throw new CheckedException("派工开工事实保存失败");
            }
            // 工序与主工单同事务进入生产，复工保留其首次实际开工原时刻。
            produceTask.setStatus(MesProduceTaskStatusEnum.PRODUCT.name());
            if (Objects.isNull(produceTask.getStartTime())) {
                produceTask.setStartTime(task.getStartTime());
            }
            if (!produceTaskService.updateById(produceTask)) {
                throw new CheckedException("工序开工事实保存失败");
            }
            if (!MesTaskStatusEnum.PRODUCT.name().equals(mainTask.getStatus())
                    && !mesTaskService.update(new LambdaUpdateWrapper<MesTaskEntity>()
                    .eq(MesTaskEntity::getId, mainTask.getId())
                    .eq(MesTaskEntity::getTenantId, task.getTenantId())
                    .eq(MesTaskEntity::getFactoryCode, task.getFactoryCode())
                    .eq(MesTaskEntity::getCode, task.getTaskCode())
                    .eq(MesTaskEntity::getStatus, mainTask.getStatus())
                    .notIn(MesTaskEntity::getStatus, MesTaskStatusEnum.CLOSE.name(), MesTaskStatusEnum.FINISH.name())
                    .set(MesTaskEntity::getStatus, MesTaskStatusEnum.PRODUCT.name()))) {
                throw new CheckedException("生产工单开工状态保存失败，整笔开工回滚");
            }
        }
        repairResumeEventService.recordActualResume(task, resumedSegment);
        return resumedSegment;
    }

	/** 同一微秒时刻登记待接收工序和已接收派工，主工单只更新状态和审计。 */
	private void publishBatchStart(MesTaskArrangeEntity arrange, MesProduceTaskEntity operation, MesTaskEntity order,
			LocalDateTime startTime) {
		String worker = SecurityUtils.getUser().getUsername();
		var arrangeUpdate = new LambdaUpdateWrapper<MesTaskArrangeEntity>()
				.eq(MesTaskArrangeEntity::getTenantId, arrange.getTenantId())
				.eq(MesTaskArrangeEntity::getFactoryCode, arrange.getFactoryCode())
				.eq(MesTaskArrangeEntity::getId, arrange.getId())
				.eq(MesTaskArrangeEntity::getTaskCode, order.getCode())
				.eq(MesTaskArrangeEntity::getProduceTaskCode, operation.getCode())
				.eq(MesTaskArrangeEntity::getStatus, MesProduceTaskStatusEnum.RECEIVE.name())
				.isNull(MesTaskArrangeEntity::getStartTime)
				.set(MesTaskArrangeEntity::getStatus, MesProduceTaskStatusEnum.PRODUCT.name())
				.set(MesTaskArrangeEntity::getStartTime, startTime)
				.set(MesTaskArrangeEntity::getMaterialGateRecordId, arrange.getMaterialGateRecordId())
				.set(MesTaskArrangeEntity::getUpdateBy, worker)
				.set(MesTaskArrangeEntity::getUpdateTime, startTime);
		if (baseMapper.update(null, arrangeUpdate) != 1) {
			throw new CheckedException("批返工派工开工状态变化，已回滚");
		}
		var operationUpdate = new LambdaUpdateWrapper<MesProduceTaskEntity>()
				.eq(MesProduceTaskEntity::getTenantId, arrange.getTenantId())
				.eq(MesProduceTaskEntity::getFactoryCode, arrange.getFactoryCode())
				.eq(MesProduceTaskEntity::getId, operation.getId())
				.eq(MesProduceTaskEntity::getTaskCode, order.getCode())
				.eq(MesProduceTaskEntity::getStatus, MesProduceTaskStatusEnum.UN_RECEIVE.name())
				.isNull(MesProduceTaskEntity::getStartTime)
				.set(MesProduceTaskEntity::getStatus, MesProduceTaskStatusEnum.PRODUCT.name())
				.set(MesProduceTaskEntity::getStartTime, startTime)
				.set(MesProduceTaskEntity::getUpdateBy, worker)
				.set(MesProduceTaskEntity::getUpdateTime, startTime);
		if (!produceTaskService.update(operationUpdate)) {
			throw new CheckedException("批返工原工序开工状态变化，已回滚");
		}
		var orderUpdate = new LambdaUpdateWrapper<MesTaskEntity>()
				.eq(MesTaskEntity::getTenantId, arrange.getTenantId())
				.eq(MesTaskEntity::getFactoryCode, arrange.getFactoryCode())
				.eq(MesTaskEntity::getId, order.getId())
				.eq(MesTaskEntity::getCode, order.getCode())
				.eq(MesTaskEntity::getStatus, MesTaskStatusEnum.DISPATCH.name())
				.set(MesTaskEntity::getStatus, MesTaskStatusEnum.PRODUCT.name())
				.set(MesTaskEntity::getUpdateBy, worker)
				.set(MesTaskEntity::getUpdateTime, startTime);
		if (!mesTaskService.update(orderUpdate)) {
			throw new CheckedException("批返工原工单开工状态变化，已回滚");
		}
	}

    /**
     * 汇合工序分别校验普通前序的冻结放行和委外前序的实际到件。接收和开工之间仍须复核库存现状。
     */
    private void assertPredecessorsFinished(MesTaskArrangeEntity arrange, MesProduceTaskEntity current, boolean resuming) {
        MesFrozenExecutionGraph graph = frozenGraph(current);
        var predecessors = graph.predecessors(current);
        var physicallyReceived = outsourceReportInput.requireStart(arrange, predecessors, resuming);
        LocalDateTime now = LocalDateTime.now();
        List<String> blocking = predecessors.stream()
                .filter(predecessor -> !physicallyReceived.contains(predecessor.getCode()))
                .filter(predecessor -> !predecessorReleased(predecessor, now))
                .map(predecessor -> graph.key(predecessor) + "/" + predecessor.getRouteName()
                        + "（" + transferWaitReason(predecessor) + "）")
                .toList();
        if (!blocking.isEmpty()) {
            throw new CheckedException("前置工序尚未全部达到转移放行条件，当前工序不能开工：" + String.join("、", blocking));
        }
    }

    /** 按原工序的转移规则解释等待原因，已登记转移时刻时以该时刻为准。 */
    private String transferWaitReason(MesProduceTaskEntity predecessor) {
        if (predecessor.getTransferReleasedTime() != null) {
            return "可转移时间 " + predecessor.getTransferReleasedTime();
        }
        if (Boolean.TRUE.equals(predecessor.getOverlapEnabled()) && predecessor.getTransferBatchQuantity() != null) {
            BigDecimal released = Objects.requireNonNullElse(predecessor.getQualityReleasedNum(), BigDecimal.ZERO);
            return "已放行 " + released.stripTrailingZeros().toPlainString() + "，转移批量 "
                    + predecessor.getTransferBatchQuantity().stripTrailingZeros().toPlainString();
        }
        return "等待整序完工并放行";
    }

    private boolean predecessorReleased(MesProduceTaskEntity predecessor, LocalDateTime now) {
        return predecessor.getTransferReleasedTime() != null
                && !predecessor.getTransferReleasedTime().isAfter(now);
    }

    private void assertAssignedWorker(MesTaskArrangeEntity task) {
        if (!isAssignedWorker(task)) {
            throw new CheckedException("当前用户不是派工任务指定的执行员工");
        }
    }

    private boolean isAssignedWorker(MesTaskArrangeEntity task) {
        MomUser currentUser = SecurityUtils.getUser();
        return currentUser != null && StrUtil.isNotBlank(currentUser.getUsername())
                && splitCsv(task.getWorkerCode()).contains(currentUser.getUsername());
    }

    private List<String> splitCsv(String value) {
        if (StrUtil.isBlank(value)) {
            return Collections.emptyList();
        }
        return Arrays.stream(value.split(","))
                .map(String::trim)
                .filter(StrUtil::isNotBlank)
                .distinct()
                .toList();
    }

    private Map<String, String> zipCsv(String codesValue, String namesValue) {
        List<String> codes = splitCsv(codesValue);
        List<String> names = splitCsv(namesValue);
        Map<String, String> result = new LinkedHashMap<>();
        for (int i = 0; i < codes.size(); i++) {
            result.put(codes.get(i), i < names.size() ? names.get(i) : codes.get(i));
        }
        return result;
    }

    /** 接收、开工及完工均核对同一派工的实物与冻结份额，返回可用于完工结算的用量。 */
    private Map<String, BigDecimal> assertToolingsCheckedIn(MesTaskArrangeEntity task, MesProduceTaskEntity produceTask) {
        return assertToolingsCheckedIn(task, produceTask, pieceReworkTooling.scope(task));
    }

    private Map<String, BigDecimal> assertToolingsCheckedIn(MesTaskArrangeEntity task, MesProduceTaskEntity produceTask,
            MesPieceReworkTooling.Scope scope) {
        Set<String> planned = new LinkedHashSet<>(splitCsv(task.getPlannedToolingCodes()));
        if (planned.isEmpty()) {
            return Map.of();
        }
        List<MesToolingExecutionEntity> records = toolingExecutionMapper.selectList(
                pieceReworkTooling.current(task, scope)
                        .in(MesToolingExecutionEntity::getStatus, List.of("CHECKED_IN", "IN_USE")));
        Set<String> checked = records.stream().map(MesToolingExecutionEntity::getToolingCode)
                .collect(Collectors.toSet());
        if (records.size() != planned.size() || !checked.equals(planned)) {
            throw new CheckedException("APS锁定工装尚未全部扫码领用，计划[" + String.join(",", planned)
                    + "]，已领用[" + String.join(",", checked) + "]");
        }
        Map<String, BigDecimal> lifeUsage = pieceReworkTooling.expectedUsage(produceTask, task, scope);
        if (!lifeUsage.keySet().equals(planned)) {
            throw new CheckedException("APS工装寿命预占与锁定工装不一致，请核对原派工");
        }
        boolean finishingSplit = MesProduceTaskStatusEnum.PRODUCT.name().equals(task.getStatus())
                && (scope.successor() || MesDispatchToolingBudget.hasShare(task));
        for (var record : records) {
            if (finishingSplit && (!"IN_USE".equals(record.getStatus()) || record.getStartTime() == null
                    || record.getCheckInTime() == null || task.getStartTime() == null)) {
                throw new CheckedException("拆派工装缺少扫码或实际开始使用记录，请核对原派工");
            }
            BigDecimal plannedUsage = record.getPlannedLifeUsage();
            if (plannedUsage == null || plannedUsage.compareTo(lifeUsage.get(record.getToolingCode())) != 0) {
                throw new CheckedException("工装[" + record.getToolingCode() + "]领用量与派工预占不符，请核对原派工");
            }
        }
        return lifeUsage;
    }

    /** 拆派固定实物沿工序原号扣减，其余正用量沿本派工完工原号结算。 */
    private void consumeToolingLife(MesTaskArrangeEntity task, MesProduceTaskEntity produceTask, LocalDateTime finishedAt) {
        var scope = pieceReworkTooling.scope(task);
        Map<String, BigDecimal> lifeUsage = assertToolingsCheckedIn(task, produceTask, scope);
        if (lifeUsage.isEmpty()) {
            return;
        }
        if (scope.successor()) {
            pieceReworkTooling.settle(produceTask, task, scope, lifeUsage, finishedAt);
            return;
        }
        if (splitToolingSettlement.settle(produceTask, task, lifeUsage)) {
            return;
        }
        String requestId = "MES_FINISH:" + task.getCode();
        MdmToolingUsageRequestDTO request = new MdmToolingUsageRequestDTO();
        request.setRequestId(requestId);
        request.setBusinessType("MES_TASK_FINISH");
        request.setBusinessCode(task.getCode());
        request.setRemark("MES派工任务完工自动扣减工装寿命");
        request.setLines(lifeUsage.entrySet().stream().filter(entry -> entry.getValue().signum() > 0).map(entry -> {
            MdmToolingUsageLineDTO line = new MdmToolingUsageLineDTO();
            line.setToolingCode(entry.getKey());
            line.setUsage(entry.getValue());
            return line;
        }).toList());
        // 零份额仍要真实扫码、归还；没有正数用量时，本地归还即可完成整笔结算。
        if (request.getLines().isEmpty()) {
            confirmToolingSettlement(task, scope, requestId, lifeUsage, List.of());
            return;
        }
        terminalExecutionGuard.beforeProductionRemoteWrite();
        var response = remoteMdmToolingService.consumeLife(request);
        if (response == null || !response.isOk() || response.getData() == null) {
            throw new CheckedException("MDM未确认工装寿命扣减，请按原派工重试完工");
        }
        confirmToolingSettlement(task, scope, requestId, lifeUsage, response.getData());
    }

    /** 先逐件核完远端回执，再将真实用量写回本派工；部分回包或本地失败可按完工原号恢复。 */
    private void confirmToolingSettlement(MesTaskArrangeEntity task, MesPieceReworkTooling.Scope scope, String requestId,
            Map<String, BigDecimal> expected, List<MdmToolingUsageResultDTO> receipts) {
        Set<String> confirmed = new HashSet<>();
        for (var receipt : receipts) {
            BigDecimal planned = receipt == null ? null : expected.get(receipt.getToolingCode());
            if (planned == null || planned.signum() <= 0 || receipt.getUsage() == null || planned.compareTo(receipt.getUsage()) != 0
                    || !confirmed.add(receipt.getToolingCode())) {
                throw new CheckedException("MDM扣减回执的工装或用量与派工不一致，请按原单核对");
            }
        }
        if (confirmed.size() != expected.values().stream().filter(value -> value.signum() > 0).count()) {
            throw new CheckedException("MDM扣减回执未包含全部计划工装，请按原派工重试完工");
        }
        LocalDateTime releaseTime = LocalDateTime.now();
        for (var entry : expected.entrySet()) {
            int released = toolingExecutionMapper.update(null, new LambdaUpdateWrapper<MesToolingExecutionEntity>()
                    .eq(MesToolingExecutionEntity::getTenantId, task.getTenantId())
                    .eq(MesToolingExecutionEntity::getFactoryCode, task.getFactoryCode())
                    .eq(MesToolingExecutionEntity::getArrangeCode, task.getCode())
                    .eq(scope.installed(), MesToolingExecutionEntity::getCompletionVersion, scope.version())
                    .eq(MesToolingExecutionEntity::getToolingCode, entry.getKey())
                    .eq(MesToolingExecutionEntity::getPlannedLifeUsage, entry.getValue())
                    .in(MesToolingExecutionEntity::getStatus, List.of("CHECKED_IN", "IN_USE"))
                    .set(MesToolingExecutionEntity::getStatus, "RELEASED")
                    .set(MesToolingExecutionEntity::getActualLifeUsage, entry.getValue())
                    .set(MesToolingExecutionEntity::getReleaseTime, releaseTime)
                    .set(MesToolingExecutionEntity::getLifeConsumptionRequestId,
                            entry.getValue().signum() > 0 ? requestId : null));
            if (released != 1) {
                throw new CheckedException("工装[" + entry.getKey() + "]归还时领用记录不符，请核对后按原单重试");
            }
        }
    }

    /**
     * 状态变更先按真实归属取工单业务锁，再锁派工并重核；与绑定出口核对/报工共序。
     * 接收也须读取锁内状态，禁止旧UN_RECEIVE实体覆盖已关闭事实。
     */
    private MesTaskArrangeEntity lockedForStateChange(Long id) {
        MesTaskArrangeEntity locked = lockArrangeForStateChange(id);
        batchReworkExecutionHold.requireReleased(locked);
        return locked;
    }

    /** 普通命令及已核原件的到站接收共用原派工锁，专项入口随后再核专用凭证。 */
    private MesTaskArrangeEntity lockArrangeForStateChange(Long id) {
        if (id == null) {
            throw new CheckedException("请选择精确派工任务");
        }
        MesTaskArrangeEntity before = executionTaskLock.arrange(id);
        MesTaskArrangeEntity locked = this.getOne(new LambdaQueryWrapper<MesTaskArrangeEntity>()
                .eq(MesTaskArrangeEntity::getId, id)
                .eq(MesTaskArrangeEntity::getTenantId, before.getTenantId())
                .eq(MesTaskArrangeEntity::getFactoryCode, before.getFactoryCode()).last("FOR UPDATE"));
        executionTaskLock.assertArrange(before, locked);
        frozenParent(locked);
        return locked;
    }

    /**
     * 必须读取同一原工单的完整实际任务集，不能先按主工序过滤掉歧义。
     */
    private MesFrozenExecutionGraph frozenGraph(MesProduceTaskEntity current) {
        return MesFrozenExecutionGraph.of(produceTaskService.list(new LambdaQueryWrapper<MesProduceTaskEntity>()
                .eq(MesProduceTaskEntity::getTenantId, current.getTenantId())
                .eq(MesProduceTaskEntity::getFactoryCode, current.getFactoryCode())
                .eq(MesProduceTaskEntity::getTaskCode, current.getTaskCode())));
    }

    /**
     * 原派工归属及执行图是出生合同，状态变更不能借同码其他任务。
     */
    private MesProduceTaskEntity frozenParent(MesTaskArrangeEntity arrange) {
        return frozenParent(arrange, false);
    }

    private MesProduceTaskEntity frozenParent(MesTaskArrangeEntity arrange, boolean lock) {
        List<MesProduceTaskEntity> matches = produceTaskService.list(new LambdaQueryWrapper<MesProduceTaskEntity>()
                .eq(MesProduceTaskEntity::getTenantId, arrange.getTenantId())
                .eq(MesProduceTaskEntity::getFactoryCode, arrange.getFactoryCode())
                .eq(MesProduceTaskEntity::getTaskCode, arrange.getTaskCode())
                .eq(MesProduceTaskEntity::getCode, arrange.getProduceTaskCode()).last(lock ? "LIMIT 2 FOR UPDATE" : "LIMIT 2"));
        if (matches.size() != 1) throw new CheckedException("派工未唯一归属原实际工序任务");
        MesProduceTaskEntity source = matches.get(0);
        MesFrozenExecutionGraph.assertArrangement(source, arrange);
        return source;
    }

    private String resolveSelectedValues(String sourceCodes, String sourceValues, List<String> selectedCodes) {
        List<String> codes = splitCsv(sourceCodes);
        List<String> values = splitCsv(sourceValues);
        List<String> selectedValues = new ArrayList<>();
        for (String selectedCode : selectedCodes) {
            int index = codes.indexOf(selectedCode);
            selectedValues.add(index >= 0 && index < values.size() ? values.get(index) : selectedCode);
        }
        return String.join(",", selectedValues);
    }

	/**
	 * 关闭
	 *
	 * @param id
	 */
	@Override
	@Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
	public void close(Long id) {
		MesTaskArrangeEntity task = lockedForStateChange(id);
		terminalExecutionGuard.assertUnoccupied(task);
		if (MesProduceTaskStatusEnum.RECEIVE.name().equals(task.getStatus())) {
			throw new CheckedException("已接收未开工任务必须走受控退派申请，不能直接关闭");
		}
		assertAssignedWorker(task);
		if (MesProduceTaskStatusEnum.CLOSE.name().equals(task.getStatus())) {
			splitToolingSettlement.reconcileClosed(task);
			return;
		}
		if (task.getStatus() == null || !Set.of("WAIT", "UN_RECEIVE", "PRODUCT", "PAUSE").contains(task.getStatus())) {
			throw new CheckedException("当前派工状态不能关闭，已完成事实不得改成关闭");
		}
		MesProduceTaskEntity produceTask = frozenParent(task);
		MesTaskEntity mainTask = mainTaskForArrange(task);
		var toolingScope = pieceReworkTooling.scope(task);
		long inUseToolings = toolingExecutionMapper.selectCount(pieceReworkTooling.current(task, toolingScope)
				.eq(MesToolingExecutionEntity::getStatus, "IN_USE"));
		if (inUseToolings > 0) {
			throw new CheckedException("加工中工装尚未进行完工寿命结算，不能直接关闭任务");
		}
		toolingExecutionMapper.update(null, new LambdaUpdateWrapper<MesToolingExecutionEntity>()
				.eq(MesToolingExecutionEntity::getTenantId, task.getTenantId())
				.eq(MesToolingExecutionEntity::getFactoryCode, task.getFactoryCode())
				.eq(MesToolingExecutionEntity::getArrangeCode, task.getCode())
				.eq(toolingScope.installed(), MesToolingExecutionEntity::getCompletionVersion, toolingScope.version())
				.eq(MesToolingExecutionEntity::getStatus, "CHECKED_IN")
				.set(MesToolingExecutionEntity::getStatus, "RELEASED")
				.set(MesToolingExecutionEntity::getReleaseTime, LocalDateTime.now()));
		LocalDateTime closeTime = LocalDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
		closeExecutionSegment(task, "CLOSE", "CANCELLED", closeTime);
		workpieceTimeService.finishForArrange(task, closeTime, "CLOSE");
		if (!this.update(new LambdaUpdateWrapper<MesTaskArrangeEntity>().eq(MesTaskArrangeEntity::getId, id)
				.set(MesTaskArrangeEntity::getStatus, MesProduceTaskStatusEnum.CLOSE.name()))) {
			throw new CheckedException("派工关闭事实保存失败");
		}
		task.setStatus(MesProduceTaskStatusEnum.CLOSE.name());
		allocationLedger.settleTerminal(task);
		// 可以停止已关闭父对象的残留派工，但不能由此恢复父对象或再次回传完工。
		if (!terminalParent(produceTask.getStatus()) && !terminalParent(mainTask.getStatus())) {
			completeParents(task, produceTask, mainTask, closeTime, true, null);
		}
	}

	/**
	 * 完工
	 *
	 * @param id
	 */
	@Override
	@org.springframework.security.access.prepost.PreAuthorize("@pms.hasPermission('mesProduceTask:finish')")
	@Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
	public void finish(Long id) {
		MesTaskArrangeEntity arrange = lockedForStateChange(id);
		assertFinishOwnerAndState(arrange);
		finishLocked(arrange, frozenParent(arrange), mainTaskForArrange(arrange), null);
	}

	/** {@inheritDoc} */
	@Override
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public MesBatchReworkFinishDTO.View readBatchFinish(Long id, String actionId) {
		MesTaskArrangeEntity arrange = readScopedArrange(id);
		MesTaskEntity order = mainTaskForArrange(arrange);
		if (!MesBatchReworkPlanAuthority.owns(order)) {
			return null;
		}
		return batchReworkFinishes.read(order, frozenParent(arrange), arrange, actionId);
	}

	/** 把工装远端写入后的业务异常和提交失败都按结果待核处理。 */
	@Override
	@org.springframework.security.access.prepost.PreAuthorize("@pms.hasPermission('mesProduceTask:finish')")
	@Transactional(propagation = Propagation.NEVER)
	public MesBatchReworkFinishDTO.View finishBatch(Long id, String raw, boolean mobile) {
		// 入口持有自己的完整事务边界，远端写入观察必须覆盖到本地物理提交结束。
		var transaction = new TransactionTemplate(transactionManager);
		transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
		AtomicBoolean remoteWrite = new AtomicBoolean();
		try {
			return terminalExecutionGuard.observeRemoteWrites(remoteWrite,
					() -> transaction.execute(status -> finishBatchInTransaction(id, raw, mobile)));
		} catch (RuntimeException failure) {
			if (remoteWrite.get()) {
				throw new MesBatchReworkFinishOutcomeUnknownException(failure);
			}
			throw failure;
		}
	}

	/** 稳定工单锁内确认原报工库存齐备，再进入实际生产完工。 */
	private MesBatchReworkFinishDTO.View finishBatchInTransaction(Long id, String raw, boolean mobile) {
		MesTaskArrangeEntity arrange = lockArrangeForStateChange(id);
		MesTaskEntity order = mainTaskForArrange(arrange, true);
		MesProduceTaskEntity operation = frozenParent(arrange, true);
		LocalDateTime observedAt = LocalDateTime.now().truncatedTo(ChronoUnit.MICROS);
		MesBatchReworkFinishDTO.View prepared = batchReworkFinishes.begin(
				order, operation, arrange, raw, observedAt, mobile);
		if (prepared.state() == MesBatchReworkFinishDTO.State.FINISHED) {
			return batchReworkFinishes.outcome(prepared, arrange);
		}
		assertFinishOwnerAndState(arrange);
		finishLocked(arrange, operation, order, prepared);
		return batchReworkFinishes.finish(order, operation, arrange, prepared);
	}

	/** 共用原派工的移动占用、实名执行人和加工状态校验。 */
	private void assertFinishOwnerAndState(MesTaskArrangeEntity arrange) {
		terminalExecutionGuard.assertUnoccupied(arrange);
		assertAssignedWorker(arrange);
		if (!MesProduceTaskStatusEnum.PRODUCT.name().equals(arrange.getStatus())) {
			throw new RuntimeException("只有加工中任务才能完工");
		}
	}

	/** 批返工与普通派工共用实际完工、工装归还、工时段及配额结算。 */
	private void finishLocked(MesTaskArrangeEntity arrange, MesProduceTaskEntity produceTask, MesTaskEntity mainTask,
			MesBatchReworkFinishDTO.View batch) {
		if (terminalParent(produceTask.getStatus()) || terminalParent(mainTask.getStatus())) {
			throw new CheckedException("父工序或工单已经关闭/完工，残留派工不能重新完成");
		}
		if (batch != null) {
			assertBatchFinishBasis(arrange, produceTask, mainTask, batch);
		}
		produceTask = checkFinishQuality(produceTask, mainTask);
		LocalDateTime finishTime = batch == null ? LocalDateTime.now().truncatedTo(ChronoUnit.MICROS)
				: LocalDateTime.parse(batch.finishedAt());
		consumeToolingLife(arrange, produceTask, finishTime);
		closeExecutionSegment(arrange, "FINISH", "CLOSED", finishTime);
		workpieceTimeService.finishForArrange(arrange, finishTime, "FINISH");
		arrange.setFinishTime(finishTime);
		arrange.setFinishHour(getFinishHour(arrange.getStartTime(), arrange.getFinishTime()));
		arrange.setStatus(MesProduceTaskStatusEnum.FINISH.name());
		// 质量同步刚刚可能增加合格放行量，只写完工字段，禁止旧整实体覆盖本事务的新质量数量。
		if (!this.update(new LambdaUpdateWrapper<MesTaskArrangeEntity>()
				.eq(MesTaskArrangeEntity::getId, arrange.getId())
				.eq(MesTaskArrangeEntity::getTenantId, arrange.getTenantId())
				.eq(MesTaskArrangeEntity::getFactoryCode, arrange.getFactoryCode())
				.set(MesTaskArrangeEntity::getFinishTime, arrange.getFinishTime())
				.set(MesTaskArrangeEntity::getFinishHour, arrange.getFinishHour())
				.set(MesTaskArrangeEntity::getStatus, MesProduceTaskStatusEnum.FINISH.name()))) {
			throw new CheckedException("派工完工事实保存失败");
		}
		allocationLedger.settleTerminal(arrange);
		completeParents(arrange, produceTask, mainTask, finishTime, false, batch);
	}

	/** 避免完工分支走旧无首段补录；实际工位及完工数量在远端工装结算前核实。 */
	private void assertBatchFinishBasis(MesTaskArrangeEntity arrange, MesProduceTaskEntity operation,
			MesTaskEntity order, MesBatchReworkFinishDTO.View batch) {
		BigDecimal quantity = new BigDecimal(batch.quantity());
		if (!MesProduceTaskStatusEnum.PRODUCT.name().equals(operation.getStatus())
				|| !MesTaskStatusEnum.PRODUCT.name().equals(order.getStatus())
				|| arrange.getCompleteNum() == null || quantity.compareTo(arrange.getCompleteNum()) != 0
				|| operation.getCompleteNum() == null || quantity.compareTo(operation.getCompleteNum()) != 0
				|| Objects.requireNonNullElse(arrange.getQualityReleasedNum(), BigDecimal.ZERO).signum() != 0
				|| Objects.requireNonNullElse(operation.getQualityReleasedNum(), BigDecimal.ZERO).signum() != 0
				|| Objects.requireNonNullElse(order.getUnInStockNum(), BigDecimal.ZERO).signum() != 0) {
			throw new CheckedException("批返工须完成原实物全部报工，产出仍须保持待复检");
		}
		dispatchReturnService.assertExecutionAllowed(arrange);
		requireExecutionSite(order, operation, arrange, batch.worksiteCode());
		startContractGuard.assertDeviceBound(arrange);
		List<MesTaskExecutionSegmentEntity> segments = executionSegmentMapper.selectList(
				new LambdaQueryWrapper<MesTaskExecutionSegmentEntity>()
						.eq(MesTaskExecutionSegmentEntity::getTenantId, arrange.getTenantId())
						.eq(MesTaskExecutionSegmentEntity::getFactoryCode, arrange.getFactoryCode())
						.eq(MesTaskExecutionSegmentEntity::getArrangeId, arrange.getId())
						.eq(MesTaskExecutionSegmentEntity::getStatus, "OPEN")
						.last("LIMIT 2 FOR UPDATE"));
		if (segments.size() != 1) {
			throw new CheckedException("原派工没有唯一的未结束生产工时段，暂不能完工");
		}
		var segment = segments.get(0);
		if (!segment.getId().toString().equals(batch.segmentId()) || !"RUN".equals(segment.getSegmentType())
				|| !Objects.equals(segment.getStartTime(), arrange.getStartTime()) || segment.getEndTime() != null) {
			throw new CheckedException("当前工时段不是批返工首次实际开工的原生产段");
		}
	}

    private MesProduceTaskEntity checkFinishQuality(MesProduceTaskEntity produceTask, MesTaskEntity mainTask) {
        MesQualityGateDecision qualityGate;
        if ("REWORK".equals(mainTask.getResourceType())) {
            // 返工工序可以完成并触发复检，但产出数量仍保持隔离，不走普通质量门自动放行。
            qualityGate = new MesQualityGateDecision().setAllowed(Boolean.TRUE).setPassed(Boolean.FALSE)
                    .setGateMode("BLOCK").setPhase("FINISH").setMessage("返工完工后等待独立复检");
        } else {
            qualityGate = qualityGateService.checkFinish(produceTask, mainTask);
            qualityGate = qualityQuantityService.reconcileForExecution(produceTask.getCode(), qualityGate);
        }
        if (!Boolean.TRUE.equals(qualityGate.getAllowed())) {
            throw new CheckedException("质量门阻断完工：" + qualityGate.getMessage());
        }
        // 数量同步可能刚刚释放了待判产出，刷新工序数量后再决定后序放行时刻。
        var refreshed = produceTaskService.getById(produceTask.getId());
        if (refreshed == null) throw new CheckedException("质量同步后原工序任务不存在");
        return refreshed;
    }

    private MesTaskEntity mainTaskForArrange(MesTaskArrangeEntity arrange) {
        return mainTaskForArrange(arrange, false);
    }

    private MesTaskEntity mainTaskForArrange(MesTaskArrangeEntity arrange, boolean lock) {
        MesTaskEntity task = mesTaskService.getOne(new LambdaQueryWrapper<MesTaskEntity>()
                .eq(MesTaskEntity::getTenantId, arrange.getTenantId())
                .eq(MesTaskEntity::getFactoryCode, arrange.getFactoryCode())
                .eq(MesTaskEntity::getCode, arrange.getTaskCode()).last(lock, "FOR UPDATE"));
        if (task == null || task.getId() == null || !Objects.equals(task.getTenantId(), arrange.getTenantId())
                || !Objects.equals(task.getFactoryCode(), arrange.getFactoryCode())
                || Arrays.stream(MesTaskStatusEnum.values()).noneMatch(state -> state.name().equals(task.getStatus()))) {
            throw new CheckedException("未找到派工任务在实际租户工厂对应的生产工单");
        }
        return task;
    }

    private boolean terminalParent(String status) {
        return status != null && Set.of("CLOSE", "FINISH").contains(status);
    }

    private void completeParents(MesTaskArrangeEntity arrange, MesProduceTaskEntity produceTask,
                                 MesTaskEntity mainTask, LocalDateTime finishTime, boolean checkQuality,
                                 MesBatchReworkFinishDTO.View batch) {
        // 本派工已结束不代表同工序的其他班次/人员派工已结束；按完整原任务集汇总。
        var completion = completionGuard.evaluate(arrange);
        if (batch != null && (!"FINISH".equals(completion.processStatus()) || completion.completedQuantity() == null
                || completion.completedQuantity().compareTo(new BigDecimal(batch.quantity())) != 0)) {
            throw new CheckedException("正式完工汇总未核到全部原实物的唯一终点和实际产量");
        }
        if (completion.processStatus() == null) {
            return;
        }
        if (checkQuality && MesProduceTaskStatusEnum.FINISH.name().equals(completion.processStatus())) {
            produceTask = checkFinishQuality(produceTask, mainTask);
            completion = completionGuard.evaluate(arrange);
        }
        boolean processFinished = MesProduceTaskStatusEnum.FINISH.name().equals(completion.processStatus());
        var processUpdate = new LambdaUpdateWrapper<MesProduceTaskEntity>()
                .eq(MesProduceTaskEntity::getId, produceTask.getId())
                .eq(MesProduceTaskEntity::getTenantId, arrange.getTenantId())
                .eq(MesProduceTaskEntity::getFactoryCode, arrange.getFactoryCode())
                .eq(MesProduceTaskEntity::getTaskCode, arrange.getTaskCode())
                .eq(MesProduceTaskEntity::getCode, arrange.getProduceTaskCode())
                .eq(MesProduceTaskEntity::getStatus, produceTask.getStatus())
                .notIn(MesProduceTaskEntity::getStatus, "CLOSE", "FINISH")
                .set(MesProduceTaskEntity::getStatus, completion.processStatus())
                .set(MesProduceTaskEntity::getFinishTime, processFinished ? finishTime : null);
        if (processFinished && produceTask.getTransferReleasedTime() == null
                && Optional.ofNullable(produceTask.getQualityReleasedNum()).orElse(BigDecimal.ZERO)
                .compareTo(Optional.ofNullable(produceTask.getCompleteNum()).orElse(BigDecimal.ZERO)) >= 0) {
            processUpdate.set(MesProduceTaskEntity::getTransferReleasedTime, finishTime.plusMinutes(
                    Optional.ofNullable(produceTask.getTransferMinutes()).orElse(0L)));
        }
        if (!produceTaskService.update(processUpdate)) throw new CheckedException("工序完工事实保存失败");

        if (completion.completedQuantity() != null) {
            MesTaskEntity task = mainTask;
            BigDecimal completedQuantity = completion.completedQuantity();
            if (!mesTaskService.update(new LambdaUpdateWrapper<MesTaskEntity>()
                    .eq(MesTaskEntity::getId, task.getId())
                    .eq(MesTaskEntity::getTenantId, arrange.getTenantId())
                    .eq(MesTaskEntity::getFactoryCode, arrange.getFactoryCode())
                    .eq(MesTaskEntity::getCode, arrange.getTaskCode())
                    .eq(MesTaskEntity::getStatus, task.getStatus())
                    .notIn(MesTaskEntity::getStatus, "CLOSE", "FINISH")
                    .set(MesTaskEntity::getStatus, MesTaskStatusEnum.FINISH.name())
                    .set(MesTaskEntity::getFinishTime, batch == null ? new Date() : finishTime)
                    .set(MesTaskEntity::getCompleteNum, completedQuantity))) {
                throw new CheckedException("生产工单完工事实保存失败");
            }
            if (batch == null && task != null && StrUtil.isNotBlank(task.getPlanNo())) {
                terminalExecutionGuard.beforeProductionRemoteWrite();
                mesTaskService.feedbackPlanCompletion(task, completedQuantity);
            }
            if (batch == null && task != null && "REWORK".equals(task.getResourceType())) {
                terminalExecutionGuard.beforeProductionRemoteWrite();
                // 本事务保存发送原件，提交后投递；本地完工不代表独立复检已确认或质量放行。
                mesTaskService.notifyReworkCompletion(task.getId(), produceTask.getCode(), completedQuantity);
            }
        }
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public MesDevicePowerReceipt deviceStart(DeviceCheckTaskStartDto dto) {
        if (dto == null || StrUtil.hasBlank(dto.getDeviceCode(), dto.getWorksiteCode())
                || dto.getDeviceCode().length() > 100 || dto.getWorksiteCode().length() > 100) {
            throw new CheckedException("设备开机必须明确设备和工位，编码不得超过100字");
        }
        String factory = actualFactoryAccess.require("write");
        if (Boolean.TRUE.equals(dto.getChangeMold())) {
            requireChangeoverOwner(dto.getExpectedTenantId(), dto.getExpectedFactoryCode(), dto.getExpectedActorUserId(), factory);
            if (StrUtil.isBlank(dto.getMoldCode()) || dto.getMoldCode().trim().length() > 100) {
                throw new CheckedException("换型目标工装编码必须明确且不超过100字，禁止先调用TPM后因本地超长回滚");
            }
        }
        dto.setDeviceCode(dto.getDeviceCode().trim());
        dto.setWorksiteCode(dto.getWorksiteCode().trim());
        dto.setMoldCode(StrUtil.trimToNull(dto.getMoldCode()));
        boolean tracked = dto.getPowerRequestId() != null;
        if (tracked) {
            var previous = stationPowerJournal.previous(dto, factory);
            if (previous != null) {
                return previous;
            }
        }
        if (!Boolean.TRUE.equals(dto.getChangeMold()) && dto.getSourceArrangeId() != null) {
            // PAD 先锁原派工再锁设备。读设备后若已完工、退派或改站，拒绝旧页面的开机请求。
            MesTaskArrangeEntity arrange = lockedForStateChange(dto.getSourceArrangeId());
            if (!Objects.equals(arrange.getActualWorksiteCode(), dto.getWorksiteCode())
                    || !Objects.equals(arrange.getShiftCode(), dto.getSourceShiftCode())
                    || !Objects.equals(arrange.getWorkshopCode(), dto.getSourceWorkshopCode())
                    || !Objects.equals(arrange.getPlannedDeviceCode(), dto.getDeviceCode())
                    || !STATION_DEVICE_STATES.contains(Objects.toString(arrange.getStatus(), ""))) {
                throw new CheckedException("派工已离开所选工站或设备已变化，请重新选择");
            }
        }
        // 开始/明确取消/完成共用设备锁；不在跨服务未知时以普通开机覆盖本地旧绑定。
        changeoverExecutionMapper.lockDevice(dto.getDeviceCode());
        if (!Boolean.TRUE.equals(dto.getChangeMold()) && changeoverExecutionMapper.selectCount(
                changeoverScope(factory).eq(MesChangeoverExecutionEntity::getDeviceCode, dto.getDeviceCode())
                        .eq(MesChangeoverExecutionEntity::getStatus, "STARTED")) > 0) {
            throw new CheckedException("设备存在进行中换型，请先查看原账，不能用普通开机覆盖绑定");
        }
        MesDeviceGateDecision precheck = deviceGateService.checkDeviceStart(
                dto.getDeviceCode(), dto.getWorksiteCode(), null);
        if (!Boolean.TRUE.equals(precheck.getAllowed())) {
            throw new CheckedException("设备运行门阻断开机：" + precheck.getMessage());
        }
        MesWorksiteMoldEntity bind = worksiteMoldService.getOne(new LambdaQueryWrapper<MesWorksiteMoldEntity>()
                .eq(MesWorksiteMoldEntity::getTenantId, TenantContextHolder.getTenantId())
                .eq(MesWorksiteMoldEntity::getFactoryCode, factory)
                .eq(MesWorksiteMoldEntity::getWorksiteCode, dto.getWorksiteCode())
                .eq(MesWorksiteMoldEntity::getDeviceCode, dto.getDeviceCode()).last("FOR UPDATE"));
        MomUser user = SecurityUtils.getUser();
        String content = "";
        // 换模
        if (Boolean.TRUE.equals(dto.getChangeMold())) {
            MesChangeoverExecutionEntity execution = requireStartedChangeover(dto);
            if (StrUtil.isEmpty(dto.getMoldCode())) {
                throw new RuntimeException("请扫描换模模具");
            }
            if (bind == null || StrUtil.isBlank(bind.getMoldCode())) {
                throw new CheckedException("当前工位与设备尚未绑定旧模具，不能直接执行换模，请先完成设备开机绑定");
            }
            String oldMoldCode = bind.getMoldCode();
            if (oldMoldCode.equals(dto.getMoldCode())) {
                throw new RuntimeException("已绑定此模具" + dto.getMoldCode() + "，无需换模");
            }
            if (!Objects.equals(execution.getFromToolingCode(), oldMoldCode)) {
                throw new CheckedException("换型开始后设备绑定工装已变化，请停止写操作并核对MES/TPM/MDM原事实，不以取消计时掩盖未知结果");
            }
            // 设备换模
            R<Boolean> changeResult = remoteDeviceCheckService.changeMold(new DeviceChangeMoldDto()
                    .setOldMoldCode(oldMoldCode).setNewMoldCode(dto.getMoldCode())
                    .setNewMoldDetailsList(dto.getMoldDetailsList()));
            if (changeResult == null || changeResult.getCode() != 0 || !Boolean.TRUE.equals(changeResult.getData())) {
                throw new CheckedException("TPM换模失败：" + (changeResult == null ? "无响应" : changeResult.getMsg()));
            }
            content = user.getName() + "于" + DateUtil.format(new Date(), "yyyy-MM-dd HH:mm:ss") + "进行换模，模具编码为：" + dto.getMoldCode();
        } else {
            String originalMold = bind == null ? null : StrUtil.trimToNull(bind.getMoldCode());
            boolean hadBinding = bind != null;
            // 暂停、关机仍保留在机模具。须在请求 TPM 前核对，避免开了新模却遗留旧模占用。
            if (originalMold != null && !originalMold.equals(dto.getMoldCode())) {
                throw new CheckedException("请扫描工位原模具 " + originalMold + " 开机，更换模具请办理换模");
            }
            dto.setBoundMoldCode(originalMold);
            if (Objects.isNull(bind)) {
                bind = new MesWorksiteMoldEntity();
                bind.setWorksiteCode(dto.getWorksiteCode());
                bind.setDeviceCode(dto.getDeviceCode());
            }
            // 设备开机
            R<Map<String, Object>> startResponse;
            if (tracked) {
                stationPowerJournal.claim(dto);
                startResponse = startWithReceipt(dto);
            } else {
                startResponse = remoteDeviceCheckService.start(dto);
            }
            if (startResponse == null || startResponse.getCode() != 0 || startResponse.getData() == null) {
                throw new CheckedException("TPM设备开机失败：" + (startResponse == null ? "无响应" : startResponse.getMsg()));
            }
            Map<String, Object> startResult = startResponse.getData();
            if (!Boolean.TRUE.equals(startResult.get("data"))) {
                String reason = Objects.toString(startResult.get("msg"), "设备点检未通过");
                if (tracked && Boolean.FALSE.equals(startResult.get("data"))) {
                    stationPowerJournal.rejected(dto.getPowerRequestId(), reason);
                }
                throw new CheckedException(reason);
            }
            // TPM 确认设备本来就在运行时，不把重扫登记成第二次开机，也不能用它改绑或清除模具。
            if (Boolean.TRUE.equals(startResult.get("alreadyRunning"))) {
                if (!Objects.equals(originalMold, StrUtil.trimToNull(dto.getMoldCode()))) {
                    throw new CheckedException("设备已运行，所选模具与原工位绑定不符，请核实开机记录或办理换模");
                }
                if (!hadBinding && !worksiteMoldService.save(bind)) {
                    throw new CheckedException("在运设备的工位关联保存失败");
                }
                return finishPowerReceipt(dto, "ALREADY_RUNNING", null);
            }
            content = user.getName() + "于" + DateUtil.format(new Date(), "yyyy-MM-dd HH:mm:ss") + "进行设备开机，设备编码为：" + dto.getDeviceCode() + "模具编码为：" + dto.getMoldCode();
        }

        // 保存开机/换模记录
        MdmDeviceEntity deviceQuery = new MdmDeviceEntity();
        deviceQuery.setDeviceCode(dto.getDeviceCode());
        R<MdmDeviceEntity> deviceResponse = deviceService.getDetails(deviceQuery);
        MdmDeviceEntity deviceEntity = deviceResponse == null ? null : deviceResponse.getData();
        MdmDeviceEntity moldEntity = null;
        if (StrUtil.isNotBlank(dto.getMoldCode())) {
            MdmDeviceEntity moldQuery = new MdmDeviceEntity();
            moldQuery.setDeviceCode(dto.getMoldCode());
            R<MdmDeviceEntity> moldResponse = deviceService.getDetails(moldQuery);
            moldEntity = moldResponse == null ? null : moldResponse.getData();
        }
        if (!Objects.equals(bind.getMoldCode(), dto.getMoldCode()) || moldEntity != null) {
            bind.setMoldName(moldEntity == null ? null : moldEntity.getDeviceName());
        }
        bind.setMoldCode(dto.getMoldCode());
        if (!worksiteMoldService.saveOrUpdate(bind)) {
            throw new CheckedException("设备实物状态已确认，工位绑定保存失败，请核实原单");
        }
        MesTaskDeviceRecordEntity deviceRecord = new MesTaskDeviceRecordEntity()
                .setDeviceCode(dto.getDeviceCode())
                .setDeviceName(Objects.nonNull(deviceEntity) ? deviceEntity.getDeviceName() : "")
                .setMoldCode(dto.getMoldCode())
                .setMoldName(Objects.nonNull(moldEntity) ? moldEntity.getDeviceName() : "")
                .setDeviceDetails(JSONUtil.toJsonStr(dto.getDeviceDetailsList()))
                .setMoldDetails(JSONUtil.toJsonStr(dto.getMoldDetailsList()))
                .setWorksiteCode(dto.getWorksiteCode())
                .setChangeMold(Boolean.TRUE.equals(dto.getChangeMold()))
                .setContent(content);
        deviceRecord.setTenantId(TenantContextHolder.getTenantId());
        deviceRecord.setFactoryCode(factory);
        if (!deviceRecordService.save(deviceRecord) || deviceRecord.getId() == null) {
            throw new CheckedException("设备实物状态已确认，工站记录保存失败，请核对原点检与工位");
        }
        if (Boolean.TRUE.equals(dto.getChangeMold())) {
            completeChangeover(dto, deviceRecord, moldEntity);
        }
        String outcome = Boolean.TRUE.equals(dto.getChangeMold()) ? "MOLD_CHANGED" : "STARTED";
        return finishPowerReceipt(dto, outcome, deviceRecord.getId().toString());
    }

    /** TPM 回包丢失时仅读原号，双方点检均已提交才能在仍持锁的本事务继续记账。 */
    private R<Map<String, Object>> startWithReceipt(DeviceCheckTaskStartDto dto) {
        R<Map<String, Object>> response;
        try {
            response = remoteDeviceCheckService.startStation(dto);
        } catch (RuntimeException unknown) {
            response = null;
        }
        if (response != null && response.isOk() && response.getData() != null) {
            return response;
        }
        if (stationPowerJournal.confirmedDuringCall(dto)) {
            return R.ok(Map.of("data", Boolean.TRUE));
        }
        throw new CheckedException("未取得本次开机的完整点检回执，请核对原工站请求");
    }

    private MesDevicePowerReceipt finishPowerReceipt(DeviceCheckTaskStartDto dto, String outcome, String recordId) {
        var receipt = new MesDevicePowerReceipt(dto.getDeviceCode(), dto.getWorksiteCode(), outcome, recordId,
                dto.getPowerRequestId(), Objects.toString(dto.getSourceArrangeId(), null));
        if (dto.getPowerRequestId() != null) {
            stationPowerJournal.finish(dto.getPowerRequestId(), receipt);
        }
        return receipt;
    }

    @Override
    public List<MesTaskExecutionSegmentEntity> listExecutionSegments(Long arrangeId) {
        if (arrangeId == null) throw new CheckedException("派工任务ID不能为空");
        return executionSegmentMapper.selectList(new LambdaQueryWrapper<MesTaskExecutionSegmentEntity>()
                .eq(MesTaskExecutionSegmentEntity::getArrangeId, arrangeId)
                .orderByAsc(MesTaskExecutionSegmentEntity::getSegmentNo));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public MesChangeoverExecutionEntity beginChangeover(MesChangeoverStartDTO dto) {
        if (dto == null || StrUtil.hasBlank(dto.getDeviceCode(), dto.getWorksiteCode(), dto.getRequestId())) {
            throw new CheckedException("开始换型必须提供请求号、设备和工位");
        }
        if (dto.getRequestId().length() > 100 || dto.getDeviceCode().length() > 100 || dto.getWorksiteCode().length() > 100) {
            throw new CheckedException("开始原号、设备和工位编码不能超过100字");
        }
        String factory = actualFactoryAccess.require("write");
        requireChangeoverOwner(dto.getExpectedTenantId(), dto.getExpectedFactoryCode(), dto.getExpectedActorUserId(), factory);
        dto.setRequestId(dto.getRequestId().trim());
        dto.setDeviceCode(dto.getDeviceCode().trim());
        dto.setWorksiteCode(dto.getWorksiteCode().trim());
        MomUser user = SecurityUtils.getUser();
        changeoverExecutionMapper.lockDevice(dto.getDeviceCode());
        MesChangeoverExecutionEntity byRequest = changeoverExecutionMapper.selectOne(
                changeoverScope(factory).eq(MesChangeoverExecutionEntity::getRequestId, dto.getRequestId()));
        if (byRequest != null) {
            if (!Objects.equals(byRequest.getDeviceCode(), dto.getDeviceCode())
                    || !Objects.equals(byRequest.getWorksiteCode(), dto.getWorksiteCode())
                    || !Objects.equals(byRequest.getStartedBy(), user.getUsername())) {
                throw new CheckedException("开始原号已被不同设备、工位或账号使用，不得覆盖");
            }
            return byRequest;
        }
        MesChangeoverExecutionEntity active = changeoverExecutionMapper.selectOne(
                changeoverScope(factory)
                        .eq(MesChangeoverExecutionEntity::getDeviceCode, dto.getDeviceCode())
                        .eq(MesChangeoverExecutionEntity::getStatus, "STARTED")
                        .last("FOR UPDATE"));
        if (active != null) {
            if (!Objects.equals(active.getWorksiteCode(), dto.getWorksiteCode())) {
                throw new CheckedException("设备已有其他工位发起的未完成换型，请先处理执行账[" + active.getId() + "]");
            }
            throw new CheckedException("设备已有进行中换型，请通过只读入口恢复原账，不另造开始原号");
        }
        MesWorksiteMoldEntity bind = worksiteMoldService.getOne(new LambdaQueryWrapper<MesWorksiteMoldEntity>()
                .eq(MesWorksiteMoldEntity::getTenantId, TenantContextHolder.getTenantId())
                .eq(MesWorksiteMoldEntity::getFactoryCode, factory)
                .eq(MesWorksiteMoldEntity::getWorksiteCode, dto.getWorksiteCode())
                .eq(MesWorksiteMoldEntity::getDeviceCode, dto.getDeviceCode()).last("FOR UPDATE"));
        if (bind == null || StrUtil.isBlank(bind.getMoldCode())) {
            throw new CheckedException("当前工位与设备尚未绑定旧工装，不能开始换型");
        }
        MesChangeoverExecutionEntity row = new MesChangeoverExecutionEntity()
                .setRequestId(dto.getRequestId().trim()).setStatus("STARTED")
                .setWorksiteCode(dto.getWorksiteCode().trim()).setDeviceCode(dto.getDeviceCode().trim())
                .setFromToolingCode(bind.getMoldCode()).setFromToolingName(bind.getMoldName())
                .setStartedTime(LocalDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS))
                .setStartedBy(user.getUsername()).setStartedByName(user.getName())
                .setSampleEligible(Boolean.FALSE).setExclusionReason("换型尚未完成")
                .setFactoryCode(factory);
        MdmDeviceEntity query = new MdmDeviceEntity();
        query.setDeviceCode(dto.getDeviceCode());
        R<MdmDeviceEntity> deviceResponse = deviceService.getDetails(query);
        if (deviceResponse == null || deviceResponse.getData() == null) {
            throw new CheckedException("无法读取设备主档，禁止开始无来源换型计时");
        }
        row.setDeviceName(deviceResponse.getData().getDeviceName());
        row.setTenantId(TenantContextHolder.getTenantId());
        if (changeoverExecutionMapper.insert(row) != 1) throw new CheckedException("开始计时账保存失败");
        return row;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void cancelChangeover(MesChangeoverCancelDTO dto) {
        if (dto == null || dto.getExecutionId() == null
                || StrUtil.hasBlank(dto.getReason(), dto.getDeviceCode(), dto.getWorksiteCode())
                || dto.getReason().length() > 500 || dto.getDeviceCode().length() > 100 || dto.getWorksiteCode().length() > 100) {
            throw new CheckedException("明确取消必须提供原账、设备、工位和1至500字实际原因");
        }
        String factory = actualFactoryAccess.require("write");
        requireChangeoverOwner(dto.getExpectedTenantId(), dto.getExpectedFactoryCode(), dto.getExpectedActorUserId(), factory);
        dto.setReason(dto.getReason().trim());
        dto.setDeviceCode(dto.getDeviceCode().trim());
        dto.setWorksiteCode(dto.getWorksiteCode().trim());
        changeoverExecutionMapper.lockDevice(dto.getDeviceCode());
        MesChangeoverExecutionEntity row = changeoverExecutionMapper.selectOne(
                changeoverScope(factory)
                        .eq(MesChangeoverExecutionEntity::getId, dto.getExecutionId()).last("FOR UPDATE"));
        if (row == null) throw new CheckedException("换型执行账不存在");
        if (!Objects.equals(row.getDeviceCode(), dto.getDeviceCode())
                || !Objects.equals(row.getWorksiteCode(), dto.getWorksiteCode())) {
            throw new CheckedException("取消目标与当前组织、设备或工位不一致");
        }
        MomUser user = SecurityUtils.getUser();
        if ("CANCELLED".equals(row.getStatus())) {
            if (!Objects.equals(row.getCancelReason(), dto.getReason())
                    || !Objects.equals(row.getCancelledBy(), user.getUsername())) {
                throw new CheckedException("原账已由不同账号或不同依据取消，请查原事实，不冒充本次取消成功");
            }
            return;
        }
        if (!"STARTED".equals(row.getStatus())) throw new CheckedException("只有进行中的换型可以取消");
        row.setStatus("CANCELLED").setCancelledTime(LocalDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS))
                .setCancelledBy(user.getUsername()).setCancelledByName(user.getName())
                .setCancelReason(dto.getReason())
                // 实际依据完整存于cancelReason；排除摘要不拼前缀造成varchar(500)超限。
                .setSampleEligible(Boolean.FALSE).setExclusionReason("换型已明确取消，实际依据见取消原因");
        if (changeoverExecutionMapper.updateById(row) != 1) throw new CheckedException("明确取消账保存失败");
    }

    private MesTaskExecutionSegmentEntity openExecutionSegment(MesTaskArrangeEntity task, LocalDateTime now) {
        now = now.truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        MesTaskExecutionSegmentEntity active = executionSegmentMapper.selectOne(
                new LambdaQueryWrapper<MesTaskExecutionSegmentEntity>()
                        .eq(MesTaskExecutionSegmentEntity::getArrangeId, task.getId())
                        .eq(MesTaskExecutionSegmentEntity::getStatus, "OPEN").last("limit 1 FOR UPDATE"));
        if (active != null && "SETUP".equals(active.getSegmentType())) {
            throw new CheckedException("请先结束或取消本派工的实际准备，再开工或复工");
        }
        if (active != null) {
            throw new CheckedException("派工任务已有未关闭生产时间段，禁止重复开工");
        }
        List<MesTaskExecutionSegmentEntity> existing = executionSegmentMapper.selectList(
                new LambdaQueryWrapper<MesTaskExecutionSegmentEntity>()
                        .eq(MesTaskExecutionSegmentEntity::getArrangeId, task.getId())
                        .orderByDesc(MesTaskExecutionSegmentEntity::getSegmentNo).last("limit 1"));
        int nextNo = existing.isEmpty() ? 1 : Optional.ofNullable(existing.get(0).getSegmentNo()).orElse(0) + 1;
        if (existing.isEmpty() && task.getStartTime() != null && task.getStartTime().isBefore(now.minusSeconds(1))) {
            executionSegmentMapper.insert(segmentOf(task, 1, task.getStartTime(), now, "CLOSED", "LEGACY_GAP",
                    false, "升级前任务缺少暂停区间，历史墙钟时间不参与校准"));
            nextNo = 2;
        }
        MesTaskExecutionSegmentEntity opened = segmentOf(task, nextNo, now, null, "OPEN", null, true, null);
        if (executionSegmentMapper.insert(opened) != 1) throw new CheckedException("加工时间段保存失败");
        return opened;
    }

    private void closeExecutionSegment(MesTaskArrangeEntity task, String reason, String targetStatus,
                                       LocalDateTime now) {
        // 先规范为PG timestamp默认微秒精度再落整秒，防止数据库舍入使段秒数与原时刻不同。
        now = now.truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        MesTaskExecutionSegmentEntity active = executionSegmentMapper.selectOne(
                new LambdaQueryWrapper<MesTaskExecutionSegmentEntity>()
                        .eq(MesTaskExecutionSegmentEntity::getArrangeId, task.getId())
                        .eq(MesTaskExecutionSegmentEntity::getStatus, "OPEN").last("limit 1 FOR UPDATE"));
        if (active != null && "SETUP".equals(active.getSegmentType())) {
            throw new CheckedException("请先在班组工时结束或取消原准备段");
        }
        if (active == null) {
            if (task.getStartTime() != null) {
                List<MesTaskExecutionSegmentEntity> latest = executionSegmentMapper.selectList(
                        new LambdaQueryWrapper<MesTaskExecutionSegmentEntity>()
                                .eq(MesTaskExecutionSegmentEntity::getArrangeId, task.getId())
                                .orderByDesc(MesTaskExecutionSegmentEntity::getSegmentNo).last("limit 1"));
                int no = latest.isEmpty() ? 1 : Optional.ofNullable(latest.get(0).getSegmentNo()).orElse(0) + 1;
                if (executionSegmentMapper.insert(segmentOf(task, no, task.getStartTime(), now, targetStatus,
                        "LEGACY_GAP", false, "升级前任务缺少连续时间段，不能作为校准样本")) != 1) {
                    throw new CheckedException("历史加工缺口段保存失败");
                }
            }
            return;
        }
        active.setEndTime(now).setDurationSeconds(Math.max(0L, Duration.between(active.getStartTime(), now).getSeconds()))
                .setStatus(targetStatus).setCloseReason(reason);
        if ("CANCELLED".equals(targetStatus)) {
            active.setSampleEligible(Boolean.FALSE).setExclusionReason("派工任务未正常完工");
        }
        if (executionSegmentMapper.updateById(active) != 1) throw new CheckedException("加工时间段关闭保存失败");
    }

    private MesTaskExecutionSegmentEntity segmentOf(MesTaskArrangeEntity task, int no, LocalDateTime start,
                                                    LocalDateTime end, String status, String closeReason,
                                                    boolean eligible, String exclusion) {
        MesTaskExecutionSegmentEntity segment = new MesTaskExecutionSegmentEntity().setArrangeId(task.getId()).setArrangeCode(task.getCode())
                .setSegmentNo(no).setSegmentType("RUN").setStartTime(start).setEndTime(end)
                .setDurationSeconds(end == null ? null : Math.max(0L, Duration.between(start, end).getSeconds()))
                .setStatus(status).setCloseReason(closeReason).setSampleEligible(eligible)
                .setExclusionReason(exclusion).setTaskCode(task.getTaskCode())
                .setProduceTaskCode(task.getProduceTaskCode()).setProcessCode(task.getRouteCode())
                .setMaterialCode(task.getMatCode())
                .setStationCode(StrUtil.blankToDefault(task.getActualWorksiteCode(), task.getPlannedWorksiteCode()))
                .setDeviceCode(task.getPlannedDeviceCode()).setWorkerCodes(task.getWorkerCode())
                .setFactoryCode(task.getFactoryCode());
        segment.setTenantId(task.getTenantId());
        return segment;
    }

    private MesChangeoverExecutionEntity requireStartedChangeover(DeviceCheckTaskStartDto dto) {
        if (dto.getChangeoverExecutionId() == null) {
            throw new CheckedException("换模必须先调用开始换型建立计时账");
        }
        MesChangeoverExecutionEntity row = changeoverExecutionMapper.selectOne(
                changeoverScope(actualFactoryAccess.require("write"))
                        .eq(MesChangeoverExecutionEntity::getId, dto.getChangeoverExecutionId()).last("FOR UPDATE"));
        if (row == null || !"STARTED".equals(row.getStatus())) {
            throw new CheckedException("换型执行账不存在或已结束");
        }
        if (!Objects.equals(row.getDeviceCode(), dto.getDeviceCode())
                || !Objects.equals(row.getWorksiteCode(), dto.getWorksiteCode())) {
            throw new CheckedException("换型执行账与当前设备或工位不一致");
        }
        return row;
    }

    /**
     * 所有物理换型原账入口显式限定实际组织；不依赖调用者可跳过的隐式过滤。
     */
    private LambdaQueryWrapper<MesChangeoverExecutionEntity> changeoverScope(String factory) {
        return new LambdaQueryWrapper<MesChangeoverExecutionEntity>()
                .eq(MesChangeoverExecutionEntity::getTenantId, TenantContextHolder.getTenantId())
                .eq(MesChangeoverExecutionEntity::getFactoryCode, factory);
    }

    /**
     * 期望值只作比对，绝不用于runAs或设置请求隔离上下文。
     */
    private void requireChangeoverOwner(String tenant, String factory, String actor, String actualFactory) {
        if (!Objects.equals(tenant, TenantContextHolder.getTenantId().toString())
                || !Objects.equals(factory, actualFactory)
                || !Objects.equals(actor, SecurityUtils.getUser().getId().toString())) {
            throw new CheckedException("观察后的实名或组织已改变，请停止原动作并重新查看，不能换头提交旧目标");
        }
    }

    private void completeChangeover(DeviceCheckTaskStartDto dto, MesTaskDeviceRecordEntity deviceRecord,
                                    MdmDeviceEntity targetTooling) {
        MesChangeoverExecutionEntity row = requireStartedChangeover(dto);
        LocalDateTime completed = LocalDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        long seconds = Math.max(0L, Duration.between(row.getStartedTime(), completed).getSeconds());
        MomUser user = SecurityUtils.getUser();
        boolean eligible = seconds > 0 && seconds <= Duration.ofHours(24).getSeconds();
        row.setStatus("COMPLETED").setToToolingCode(dto.getMoldCode())
                .setToToolingName(targetTooling == null ? dto.getMoldCode() : targetTooling.getDeviceName())
                .setCompletedTime(completed).setCompletedBy(user.getUsername()).setCompletedByName(user.getName())
                .setDurationSeconds(seconds).setInspectionSnapshot(JSONUtil.toJsonStr(dto.getMoldDetailsList()))
                .setDeviceRecordId(deviceRecord.getId()).setSampleEligible(eligible)
                .setExclusionReason(eligible ? null : "换型耗时为0或超过24小时，需人工复核后才能参与校准");
        changeoverExecutionMapper.updateById(row);
    }


    /**
     * 拿到原工单锁后再锁工位。锁和占用读取分成两条 SQL，让等待方在读已提交事务中看到上一笔接收。
     * 同工位不同人员仍按各自派工的原人员范围检查。
     */
    private void requireStationFree(MesTaskArrangeEntity arrange, String site, boolean receiving) {
        if (StrUtil.isBlank(arrange.getShiftCode())) {
            throw new CheckedException("派工缺少班次，无法核对工位占用");
        }
        String key = JSONUtil.toJsonStr(List.of("MES_STATION_OCCUPANCY", arrange.getTenantId(),
                arrange.getFactoryCode(), arrange.getShiftCode(), site));
        if (baseMapper.lockStationOccupancy(key) != 1) {
            throw new CheckedException("未取得工位占用锁，请重新核对派工");
        }
        var conflicts = baseMapper.stationConflicts(arrange.getTenantId(), arrange.getFactoryCode(),
                arrange.getShiftCode(), site, SecurityUtils.getUser().getUsername(), arrange.getId(), receiving, 1);
        if (!conflicts.isEmpty()) {
            throw new CheckedException("当前班次工位【" + site + "】已有本人派工【" + conflicts.get(0) + "】占用");
        }
    }

    private Integer getFinishHour(LocalDateTime startTime, LocalDateTime endTime) {
        Duration duration = Duration.between(startTime, endTime);
        return (int) duration.toHours();
    }
}
