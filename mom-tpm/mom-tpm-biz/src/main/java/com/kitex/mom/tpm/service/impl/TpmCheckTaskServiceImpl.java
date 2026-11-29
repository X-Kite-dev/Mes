package com.kitex.mom.tpm.service.impl;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.kitex.common.core.constant.CommonConstants;
import com.kitex.common.core.constant.enums.YesNoEnum;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.common.security.service.MomUser;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.common.seq.api.feign.RemoteSeqConfigService;
import com.kitex.mom.mdm.dto.MdmStationPowerProof;
import com.kitex.mom.mdm.dto.MdmInspectionPowerCommand;
import com.kitex.mom.mdm.entity.MdmDeviceEntity;
import com.kitex.mom.mdm.enums.DeviceStateEnum;
import com.kitex.mom.mdm.enums.YesOrNoStateEnum;
import com.kitex.mom.mdm.feign.RemoteDeviceService;
import com.kitex.mom.tpm.dto.DeviceChangeMoldDto;
import com.kitex.mom.tpm.dto.DeviceCheckTaskStartDto;
import com.kitex.mom.tpm.dto.TpmStationPowerObservation;
import com.kitex.mom.tpm.dto.TpmStationPowerOriginal;
import com.kitex.mom.tpm.dto.TpmCheckTaskDTO;
import com.kitex.mom.tpm.entity.*;
import com.kitex.mom.tpm.enums.*;
import com.kitex.mom.tpm.event.EventPublisherUtil;
import com.kitex.mom.tpm.mapper.TpmCheckTaskMapper;
import com.kitex.mom.tpm.mapper.TpmDeviceItemMapper;
import com.kitex.mom.tpm.mapper.TpmMaintenanceTaskMapper;
import com.kitex.mom.tpm.mapper.TpmRepairTaskMapper;
import com.kitex.mom.tpm.service.*;
import lombok.AllArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 点/巡检任务
 *
 * @author kitex
 * @date 2025-02-18 17:49:05
 */
@Service
@AllArgsConstructor
public class TpmCheckTaskServiceImpl extends ServiceImpl<TpmCheckTaskMapper, TpmCheckTaskEntity> implements TpmCheckTaskService {

    private final TpmCheckTaskDetailsService tpmCheckTaskDetailsService;
    private final TpmCheckRecordService tpmCheckRecordService;
    private final RemoteDeviceService remoteDeviceService;
    private final TpmDeviceItemMapper deviceItems;
    private final TpmInspectionAccess inspectionAccess;
    private final RemoteSeqConfigService remoteSeqConfigService;
    private final EventPublisherUtil eventPublisherUtil;
    private final TpmDeviceMoldRelaService moldRelaService;
    private final TpmPlanEventOutboxService tpmPlanEventOutboxService;
    private final TpmRepairTaskMapper tpmRepairTaskMapper;
    private final TpmMaintenanceTaskMapper tpmMaintenanceTaskMapper;

    private static void require(boolean condition, String message) {
        if (!condition) throw new CheckedException(message);
    }

    /**
     * 获取任务明细
     *
     * @param id id
     * @return byId
     */
    @Override
    public TpmCheckTaskEntity getTaskById(Long id) {
        //查询主表
        var scope = inspectionAccess.current(false);
        TpmCheckTaskEntity byId = getOne(new LambdaQueryWrapper<TpmCheckTaskEntity>()
                .eq(TpmCheckTaskEntity::getTenantId, scope.tenant())
                .eq(TpmCheckTaskEntity::getFactoryCode, scope.factory())
                .eq(TpmCheckTaskEntity::getId, id));
        require(byId != null, "点检任务不存在");
		byId.setDetailsList(tpmCheckTaskDetailsService.forTask(byId.getId()));
        return byId;
    }

    /**
     * 任务处理
     *
     * @param tpmCheckTask 任务
     * @return 处理结果
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public Boolean handle(TpmCheckTaskEntity tpmCheckTask) {
        return completeInspection(tpmCheckTask, true);
    }

    /**
     * 办结原检项。独立开机任务通过后办理设备运行；工站即时点检由外层在设备、模具均通过后统一办理。
     */
    private boolean completeInspection(TpmCheckTaskEntity tpmCheckTask, boolean startOnCompletion) {
        require(tpmCheckTask != null && tpmCheckTask.getId() != null, "点检任务ID不能为空");
        var scope = inspectionAccess.current(true);
        TpmCheckTaskEntity task = this.getOne(new LambdaQueryWrapper<TpmCheckTaskEntity>()
                .eq(TpmCheckTaskEntity::getTenantId, scope.tenant())
                .eq(TpmCheckTaskEntity::getFactoryCode, scope.factory())
                .eq(TpmCheckTaskEntity::getId, tpmCheckTask.getId()).last("FOR UPDATE"));
        require(task != null, "点检任务不存在");
        require(!CheckTaskStateEnum.HANDLE.getCode().equals(task.getState()), "点检任务已完成，禁止重复处理");
        require(!CheckTaskStateEnum.WAIT.getCode().equals(task.getState()), "点检任务尚未指派，不能处理");
        MomUser user = SecurityUtils.getUser();
        if (StrUtil.isNotBlank(task.getHandlePersonCode())) {
            require(Objects.equals(task.getHandlePersonCode(), user.getUsername()), "仅任务被指派人可以提交点检结果");
        }

		List<TpmCheckTaskDetailsEntity> storedDetails = tpmCheckTaskDetailsService.forTask(task.getId());
        List<TpmCheckTaskDetailsEntity> submitted = tpmCheckTask.getDetailsList();
        require(CollUtil.isNotEmpty(storedDetails) && CollUtil.isNotEmpty(submitted), "点检任务明细不能为空");
        require(storedDetails.size() == submitted.size(), "点检任务明细数量与服务端记录不一致");
        Map<Long, TpmCheckTaskDetailsEntity> inputById = submitted.stream()
                .filter(item -> item.getId() != null)
                .collect(Collectors.toMap(TpmCheckTaskDetailsEntity::getId, Function.identity(),
                        (left, right) -> {
                            throw new CheckedException("点检任务明细存在重复ID");
                        }));
        require(inputById.size() == storedDetails.size(), "点检任务明细ID不完整");
        for (TpmCheckTaskDetailsEntity detail : storedDetails) {
            TpmCheckTaskDetailsEntity input = inputById.get(detail.getId());
            require(input != null, "提交了不属于当前任务的点检明细");
            detail.setResult(StrUtil.trim(input.getResult()));
            detail.setRemark(StrUtil.trim(input.getRemark()));
            evaluate(detail);
        }

        long unfinished = storedDetails.stream().filter(item -> StrUtil.isBlank(item.getResult())).count();
        if (unfinished > 0) {
            if (unfinished < storedDetails.size()) task.setState(CheckTaskStateEnum.ING.getCode());
            require(tpmCheckTaskDetailsService.updateBatchById(storedDetails), "点检任务明细保存失败");
            require(this.updateById(task), "点检任务进度保存失败");
            return Boolean.TRUE;
        }

        LocalDateTime now = LocalDateTime.now();
        List<TpmCheckTaskDetailsEntity> failed = storedDetails.stream()
                .filter(item -> YesOrNoStateEnum.NO.getCode().equals(item.getJudgeResult())).toList();
        String highestAction = failed.stream().map(this::normalizedFailureAction)
                .max(Comparator.comparingInt(CheckFailureActionEnum::priority))
                .orElse(CheckFailureActionEnum.WARN.getCode());
        task.setJudgeResult(failed.isEmpty() ? YesOrNoStateEnum.YES.getCode() : YesOrNoStateEnum.NO.getCode());
        task.setFailureAction(failed.isEmpty() ? null : highestAction);
        task.setState(CheckTaskStateEnum.HANDLE.getCode());
        task.setHandleTime(now);
        deviceItems.lockDevice(scope.tenant(), scope.factory(), task.getDeviceCode());
        MdmDeviceEntity device = getDevice(task.getDeviceCode());
        boolean productionBlocking = !failed.isEmpty() && !CheckFailureActionEnum.WARN.getCode().equals(highestAction);
        if (productionBlocking) {
            require(StrUtil.isNotBlank(tpmCheckTask.getBlockReason()), "存在封锁生产的不合格项，必须填写生产封锁原因");
            require(tpmCheckTask.getBlockReason().trim().length() <= 1000, "生产封锁原因不能超过1000字");
            LocalDateTime recovery = tpmCheckTask.getExpectedRecoveryTime();
            String forecastReason = StrUtil.trim(tpmCheckTask.getRecoveryForecastReason());
            Integer defaultMinutes = failed.stream()
                    .filter(item -> !CheckFailureActionEnum.WARN.getCode().equals(normalizedFailureAction(item)))
                    .map(TpmCheckTaskDetailsEntity::getDefaultRecoveryMinutes).filter(Objects::nonNull)
                    .filter(value -> value > 0).max(Integer::compareTo).orElse(null);
            if (recovery == null && defaultMinutes != null) {
                recovery = now.plusMinutes(defaultMinutes);
                forecastReason = "依据点检项目冻结的默认恢复时长" + defaultMinutes + "分钟自动推算";
            }
            if (recovery != null) {
                require(recovery.isAfter(now), "预计恢复时间必须晚于生产封锁时间");
                require(StrUtil.isNotBlank(forecastReason), "填写预计恢复时间时必须同时提供预测依据");
                require(forecastReason.trim().length() <= 500, "预计恢复预测依据不能超过500字");
            }
            task.setBlockStatus("BLOCKED");
            task.setBlockReason(tpmCheckTask.getBlockReason().trim());
            task.setBlockTime(now);
            task.setExpectedRecoveryTime(recovery);
            task.setRecoveryForecastReason(forecastReason);
            task.setBlockOperatorCode(user.getUsername());
            task.setBlockOperatorName(user.getName());
            task.setDeviceStateBeforeBlock(device.getDeviceState());
            task.setDeviceUsableBeforeBlock(device.getDeviceUsable());
            if (!List.of(DeviceStateEnum.REPAIR.getCode(), DeviceStateEnum.MAINTENANCE.getCode(), DeviceStateEnum.SCRAP.getCode())
                    .contains(device.getDeviceState())) {
                device.setDeviceState(DeviceStateEnum.PAUSE.getCode());
                device.setDeviceUsable(YesNoEnum.NO.getCode());
            }
        } else {
            task.setBlockStatus("NONE");
        }
        require(tpmCheckTaskDetailsService.updateBatchById(storedDetails), "点检任务明细保存失败");
        require(this.updateById(task), "点检任务处理结果保存失败");
        TpmCheckRecordEntity checkRecord = new TpmCheckRecordEntity();
        BeanUtils.copyProperties(task, checkRecord, "id");
		checkRecord.setTaskId(task.getId());
        require(tpmCheckRecordService.save(checkRecord), "点检记录保存失败");
        if (productionBlocking) {
            updateDevice(device, "点检封锁状态同步失败");
            tpmPlanEventOutboxService.enqueueCheckUnavailable(task);
        } else if (startOnCompletion && CheckTaskSourceEnum.POWER.getCode().equals(task.getSource())) {
            requirePowerEligibility(device);
            if (!DeviceStateEnum.RUNNING.getCode().equals(device.getDeviceState())) {
                applyPower(device, null, null);
                recordPowerOn(device, task, user);
            }
        }
        return Boolean.TRUE;
    }

	/** {@inheritDoc} */
	@Override
	public TpmCheckTaskDTO.ReleaseState releaseState(Long taskId) {
		var task = releaseTask(taskId);
		return new TpmCheckTaskDTO.ReleaseState(task.getId().toString(), task.getTenantId().toString(),
				task.getFactoryCode(), task.getDeviceCode(), task.getBlockStatus(), task.getReleaseRequestId(),
				task.getRelatedRepairTaskCode());
	}

	/** 供解除岗位选单及回读。实际解除时由写入口另外锁定同一任务。 */
	private TpmCheckTaskEntity releaseTask(Long taskId) {
		var scope = inspectionAccess.current(true);
		var task = getOne(new LambdaQueryWrapper<TpmCheckTaskEntity>()
				.eq(TpmCheckTaskEntity::getTenantId, scope.tenant())
				.eq(TpmCheckTaskEntity::getFactoryCode, scope.factory())
				.eq(TpmCheckTaskEntity::getId, taskId));
		require(task != null, "当前工厂未找到原点检任务");
		return task;
	}

	/** {@inheritDoc} */
	@Override
	@Transactional(readOnly = true)
	public TpmCheckTaskDTO.ReleaseRepairs releaseRepairs(Long taskId, String keyword, int page) {
		String filter = StrUtil.trimToEmpty(keyword);
		require(taskId != null && taskId > 0 && page > 0 && filter.length() <= 100, "维修单查询条件无效");
		var task = releaseTask(taskId);
		require("BLOCKED".equals(task.getBlockStatus())
				&& CheckFailureActionEnum.REPAIR.getCode().equals(task.getFailureAction()), "请选择当前工厂转维修且尚未解除的点检封锁");
		var repairs = tpmRepairTaskMapper.selectPage(new Page<>(page, 20), completedRepairs(task)
				.select(TpmRepairTaskEntity::getTaskCode, TpmRepairTaskEntity::getRepairTime)
				.like(!filter.isEmpty(), TpmRepairTaskEntity::getTaskCode, filter)
				.orderByDesc(TpmRepairTaskEntity::getId));
		var items = repairs.getRecords().stream()
				.map(repair -> new TpmCheckTaskDTO.RepairOption(repair.getTaskCode(), repair.getRepairTime()))
				.toList();
		return new TpmCheckTaskDTO.ReleaseRepairs(taskId.toString(), task.getTenantId().toString(), task.getFactoryCode(),
				task.getDeviceCode(), page, repairs.getTotal(), items);
	}

	/** 选单和正式解除采用同一范围；不同工厂的同码设备不能提供本次维修证据。 */
	private LambdaQueryWrapper<TpmRepairTaskEntity> completedRepairs(TpmCheckTaskEntity task) {
		return new LambdaQueryWrapper<TpmRepairTaskEntity>()
				.eq(TpmRepairTaskEntity::getTenantId, task.getTenantId())
				.eq(TpmRepairTaskEntity::getFactoryCode, task.getFactoryCode())
				.eq(TpmRepairTaskEntity::getDeviceCode, task.getDeviceCode())
				.eq(TpmRepairTaskEntity::getState, RepairStateEnum.COMPLETE.getCode())
				.isNotNull(TpmRepairTaskEntity::getTaskCode)
				.ne(TpmRepairTaskEntity::getTaskCode, "");
	}

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Boolean releaseBlock(TpmCheckTaskDTO.ReleaseCommand command) {
        require(command != null && command.getTaskId() != null && StrUtil.isNotBlank(command.getRequestId())
                        && StrUtil.isNotBlank(command.getReleaseReason()) && StrUtil.isNotBlank(command.getReleaseEvidence()),
                "封锁解除必须提供任务、幂等号、解除原因和证据");
        require(command.getRequestId().trim().length() <= 128, "解除请求幂等号不能超过128字");
        require(command.getReleaseReason().trim().length() <= 500, "解除原因不能超过500字");
        require(command.getReleaseEvidence().trim().length() <= 800, "解除证据不能超过800字");
        require(StrUtil.isBlank(command.getRelatedRepairTaskCode()) || command.getRelatedRepairTaskCode().trim().length() <= 100,
                "关联维修任务编码不能超过100字");
        var scope = inspectionAccess.current(true);
        TpmCheckTaskEntity task = this.getOne(new LambdaQueryWrapper<TpmCheckTaskEntity>()
                .eq(TpmCheckTaskEntity::getTenantId, scope.tenant())
                .eq(TpmCheckTaskEntity::getFactoryCode, scope.factory())
                .eq(TpmCheckTaskEntity::getId, command.getTaskId()).last("FOR UPDATE"));
        require(task != null, "点检任务不存在");
        MomUser user = SecurityUtils.getUser();
        String repairTaskCode = StrUtil.trimToNull(command.getRelatedRepairTaskCode());
        if ("RELEASED".equals(task.getBlockStatus())) {
            require(Objects.equals(task.getReleaseOperatorCode(), user.getUsername()), "该点检封锁已由其他人员解除，请核对原任务");
            require(Objects.equals(task.getReleaseRequestId(), command.getRequestId().trim())
                            && Objects.equals(task.getReleaseReason(), command.getReleaseReason().trim())
                            && Objects.equals(task.getReleaseEvidence(), command.getReleaseEvidence().trim())
                            && Objects.equals(StrUtil.trimToNull(task.getRelatedRepairTaskCode()), repairTaskCode),
                    "生产封锁已由其他请求解除，禁止使用不同内容重放");
            return Boolean.TRUE;
        }
        require("BLOCKED".equals(task.getBlockStatus()), "当前点检任务不存在待解除的生产封锁");
        require(!Objects.equals(task.getBlockOperatorCode(), user.getUsername()), "封锁发起人与解除人必须分离");
        if (CheckFailureActionEnum.REPAIR.getCode().equals(task.getFailureAction())) {
            require(repairTaskCode != null, "转维修封锁必须关联已完成的维修任务");
        }
        if (repairTaskCode != null) {
            var repairs = tpmRepairTaskMapper.selectList(completedRepairs(task)
                    .select(TpmRepairTaskEntity::getId)
                    .eq(TpmRepairTaskEntity::getTaskCode, repairTaskCode)
                    .last("LIMIT 2 FOR SHARE"));
            require(repairs.size() == 1, "关联维修任务须为当前工厂、本设备唯一的已完成维修单，请重新选择");
        }
        LocalDateTime now = LocalDateTime.now();
        task.setBlockStatus("RELEASED");
        task.setReleaseRequestId(command.getRequestId().trim());
        task.setReleaseReason(command.getReleaseReason().trim());
        task.setReleaseEvidence(command.getReleaseEvidence().trim());
        task.setRelatedRepairTaskCode(repairTaskCode);
        task.setReleaseOperatorCode(user.getUsername());
        task.setReleaseOperatorName(user.getName());
        task.setReleasedTime(now);
        require(this.updateById(task), "点检生产封锁解除结果保存失败");
        tpmPlanEventOutboxService.markCheckRecovered(task, command.getReleaseEvidence().trim());

        if (!hasOtherActiveBlock(task) && !hasOpenRepairOrMaintenance(task.getTenantId(), task.getFactoryCode(), task.getDeviceCode())) {
            MdmDeviceEntity device = getDevice(task.getDeviceCode());
            if (DeviceStateEnum.PAUSE.getCode().equals(device.getDeviceState())) {
                String restoredState = task.getDeviceStateBeforeBlock();
                if (StrUtil.isBlank(restoredState) || DeviceStateEnum.PAUSE.getCode().equals(restoredState)) {
                    restoredState = CheckTaskSourceEnum.POWER.getCode().equals(task.getSource())
                            ? DeviceStateEnum.RUNNING.getCode() : DeviceStateEnum.IDLE.getCode();
                }
                device.setDeviceState(restoredState);
                device.setDeviceUsable(CheckTaskSourceEnum.POWER.getCode().equals(task.getSource())
                        ? YesNoEnum.YES.getCode() : StrUtil.blankToDefault(task.getDeviceUsableBeforeBlock(), YesNoEnum.YES.getCode()));
                updateDevice(device, "点检封锁解除后设备状态恢复失败");
            }
        }
        return Boolean.TRUE;
    }

    /**
     * 新增点检任务
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public Boolean addTask(String deviceCode) {
        require(StrUtil.isNotBlank(deviceCode), "请选择开机点检设备");
        lockPowerResources(deviceCode, null);
        MdmDeviceEntity data = getDevice(deviceCode);
        requirePowerEligibility(data);
        require(!hasPendingPowerTask(data), "已创建开机点检任务，请先办理原任务");
        List<TpmDeviceItemEntity> items = spotItems(data);

        // 这里只产生待指派任务。设备状态与开机履历由实际通过点检并取得 MDM 回执的入口登记。
        String taskCode = nextTaskCode();
        TpmCheckTaskEntity task = new TpmCheckTaskEntity();
        task.setTaskCode(taskCode);
        task.setType(CheckTypeEnum.SPOT.getCode());
        task.setSource(CheckTaskSourceEnum.POWER.getCode());
        task.setTenantId(data.getTenantId());
        task.setFactoryCode(data.getFactoryCode());
        task.setDeviceCode(data.getDeviceCode());
        task.setDeviceName(data.getDeviceName());
        task.setState(CheckTaskStateEnum.WAIT.getCode());
        //构建子表数据
        List<TpmCheckTaskDetailsEntity> detailsList = new ArrayList<>();
        for (TpmDeviceItemEntity tpmCheckItemEntity : items) {
            TpmCheckTaskDetailsEntity checkTaskDetail = new TpmCheckTaskDetailsEntity();
            BeanUtils.copyProperties(tpmCheckItemEntity, checkTaskDetail, "id");
            checkTaskDetail.setItemCode(tpmCheckItemEntity.getCode());
            checkTaskDetail.setItemName(tpmCheckItemEntity.getName());
            detailsList.add(checkTaskDetail);
        }
        require(this.save(task), "开机点检任务保存失败");
		tpmCheckTaskDetailsService.saveForTask(task, detailsList);
        return true;
    }

    /**
     * 批量指派人员
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public Boolean assign(List<Long> ids, String handlePersonCode, String handlePersonName) {
        require(CollUtil.isNotEmpty(ids) && ids.stream().allMatch(Objects::nonNull)
                        && StrUtil.isNotBlank(handlePersonCode) && StrUtil.isNotBlank(handlePersonName),
                "指派任务、处理人编码和名称不能为空");
        List<Long> distinctIds = ids.stream().distinct().toList();
        var scope = inspectionAccess.current(true);
        List<TpmCheckTaskEntity> checkTaskEntities = this.list(new LambdaQueryWrapper<TpmCheckTaskEntity>()
                .eq(TpmCheckTaskEntity::getTenantId, scope.tenant())
                .eq(TpmCheckTaskEntity::getFactoryCode, scope.factory())
                .in(TpmCheckTaskEntity::getId, distinctIds).orderByAsc(TpmCheckTaskEntity::getId).last("FOR UPDATE"));
        require(checkTaskEntities.size() == distinctIds.size(), "部分点检任务不存在或超出当前数据范围");
        require(checkTaskEntities.stream().allMatch(item -> CheckTaskStateEnum.WAIT.getCode().equals(item.getState())),
                "仅待指派点检任务允许指派处理人");
        checkTaskEntities.forEach(item -> {
            item.setState(CheckTaskStateEnum.ASSIGNED.getCode());
            item.setHandlePersonCode(handlePersonCode);
            item.setHandlePersonName(handlePersonName);
        });
        return this.updateBatchById(checkTaskEntities);
    }

    /** {@inheritDoc} */
    @Override
    public TpmStationPowerObservation observeStationPower(String requestId) {
        var proof = stationSource(requestId);
        return proof == null ? null : observation(proof);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public TpmStationPowerOriginal stationPowerOriginal(String requestId) {
        var proof = stationSource(requestId);
        require(proof != null && proof.appliedAt() != null, "当前工厂没有完整的原设备状态凭证");
        var result = observation(proof);
        require(result.inspectionCommitted(), "原设备或模具点检尚未办结，不能补登");
        return new TpmStationPowerOriginal(result, proof.appliedAt(), originalInspection(proof.deviceTaskId()),
                proof.moldTaskId() == null ? null : originalInspection(proof.moldTaskId()));
    }

    private TpmStationPowerOriginal.Inspection originalInspection(String taskId) {
        var task = getTaskById(Long.valueOf(taskId));
        return new TpmStationPowerOriginal.Inspection(task.getDeviceName(), task.getDetailsList());
    }

    private MdmStationPowerProof stationSource(String requestId) {
        inspectionAccess.current(false);
        var response = remoteDeviceService.stationPowerProof(requestId);
        require(response != null && response.isOk(), "设备主档回执暂不可读");
        var proof = response.getData();
        if (proof == null) {
            return null;
        }
        require(requestId.equals(proof.requestId()), "设备状态回执与原请求不符");
        return proof;
    }

    private TpmStationPowerObservation observation(MdmStationPowerProof proof) {
        var scope = inspectionAccess.current(false);
        boolean complete = baseMapper.hasCompletedPower(Long.parseLong(proof.deviceTaskId()), scope.tenant(),
                scope.factory(), proof.deviceCode());
        if (proof.moldTaskId() != null) {
            complete &= baseMapper.hasCompletedPower(Long.parseLong(proof.moldTaskId()), scope.tenant(),
                    scope.factory(), proof.moldCode());
        }
        return new TpmStationPowerObservation(proof.requestId(), proof.arrangeId(), proof.worksiteCode(), proof.deviceCode(),
                proof.moldCode(), proof.deviceTaskId(), proof.moldTaskId(), complete);
    }

    private MdmDeviceEntity getDevice(String deviceCode) {
        var scope = inspectionAccess.current(true);
        return inspectionAccess.requireDevices(scope, Collections.singletonList(deviceCode)).get(deviceCode);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> start(DeviceCheckTaskStartDto startDto) {
        Map<String, Object> resultMap = new HashMap<>();
        resultMap.put("data", Boolean.FALSE);
        require(startDto != null && StrUtil.isNotBlank(startDto.getDeviceCode()), "设备开机参数不完整");
        MomUser user = SecurityUtils.getUser();
        String moldCode = StrUtil.trimToNull(startDto.getMoldCode());
        require(!startDto.getDeviceCode().equals(moldCode), "设备与模具须为不同实物");
        lockPowerResources(startDto.getDeviceCode(), moldCode);
        MdmDeviceEntity device = getDevice(startDto.getDeviceCode());
        requirePowerEligibility(device);
        require(!hasPendingPowerTask(device), "设备已有待办开机点检，请办理原任务");

        MdmDeviceEntity mold = null;
        if (moldCode != null) {
            List<TpmDeviceMoldRelaEntity> relations = moldRelaService.getListByDeviceCodes(List.of(device.getDeviceCode()));
            require(relations.stream().anyMatch(row -> moldCode.equals(row.getMoldCode())), "设备与模具未设置绑定关系");
            mold = getDevice(moldCode);
            require(!hasPendingPowerTask(mold), "模具已有待办开机点检，请办理原任务");
        }
        if (DeviceStateEnum.RUNNING.getCode().equals(device.getDeviceState())) {
            if (mold != null) {
                requirePowerState(mold);
                require(DeviceStateEnum.RUNNING.getCode().equals(mold.getDeviceState())
                        && YesNoEnum.NO.getCode().equals(mold.getDeviceUsable()), "设备已开机，所选模具未在机，请核对原绑定");
            }
            resultMap.put("data", Boolean.TRUE);
            resultMap.put("alreadyRunning", Boolean.TRUE);
            return resultMap;
        }

        TpmCheckTaskEntity moldCheck = null;
        if (mold != null) {
            requirePowerState(mold);
            require(YesNoEnum.YES.getCode().equals(mold.getDeviceUsable())
                    || (YesNoEnum.NO.getCode().equals(mold.getDeviceUsable()) && moldCode.equals(startDto.getBoundMoldCode())),
                    "所选模具不可用，且未核实为当前工位原占用");
            require(!DeviceStateEnum.RUNNING.getCode().equals(mold.getDeviceState()), "所选模具已开机，请核对占用");
            moldCheck = executeImmediateCheck(mold, startDto.getMoldDetailsList(), user);
            if ("BLOCKED".equals(moldCheck.getBlockStatus())) {
                resultMap.put("msg", "模具点检不合格，已封锁");
                return resultMap;
            }
        }
        TpmCheckTaskEntity deviceCheck = executeImmediateCheck(device, startDto.getDeviceDetailsList(), user);
        if ("BLOCKED".equals(deviceCheck.getBlockStatus())) {
            resultMap.put("msg", "设备点检不合格，已封锁");
            return resultMap;
        }
        if (startDto.getPowerRequestId() == null) {
            applyPower(device, mold, null);
        } else {
            applyStationPower(startDto, device, mold, deviceCheck, moldCheck);
        }
        if (mold != null) {
            recordPowerOn(mold, moldCheck, user);
        }
        recordPowerOn(device, deviceCheck, user);
        resultMap.put("data", Boolean.TRUE);
        return resultMap;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Boolean changeMold(DeviceChangeMoldDto moldDto) {
        require(moldDto != null && StrUtil.isNotBlank(moldDto.getOldMoldCode())
                && StrUtil.isNotBlank(moldDto.getNewMoldCode()), "换模参数不完整");
        MomUser user = SecurityUtils.getUser();
        require(!moldDto.getNewMoldCode().equals(moldDto.getOldMoldCode()), "新旧模具须为不同实物");
        lockPowerResources(moldDto.getOldMoldCode(), moldDto.getNewMoldCode());
        MdmDeviceEntity oldMold = getDevice(moldDto.getOldMoldCode());
        requirePowerState(oldMold);
        require(DeviceStateEnum.RUNNING.getCode().equals(oldMold.getDeviceState())
                && YesNoEnum.NO.getCode().equals(oldMold.getDeviceUsable()), "旧模具未在机，请核实原占用");
        MdmDeviceEntity newMold = getDevice(moldDto.getNewMoldCode());
        requirePowerEligibility(newMold);
        require(!hasPendingPowerTask(newMold), "新模具已有待办开机点检，请办理原任务");
        require(!DeviceStateEnum.RUNNING.getCode().equals(newMold.getDeviceState()), "新模具已开机，请核对占用");
        TpmCheckTaskEntity check = executeImmediateCheck(newMold, moldDto.getNewMoldDetailsList(), user);
        if ("BLOCKED".equals(check.getBlockStatus())) {
            return Boolean.FALSE;
        }
        applyPower(null, newMold, oldMold);
        recordPowerOn(newMold, check, user);
        eventPublisherUtil.publishDeviceLifeCycleEvent(entity -> {
            entity.setDeviceCode(oldMold.getDeviceCode());
            entity.setDeviceName(oldMold.getDeviceName());
            entity.setEventCode(null);
            entity.setOperator(user.getName() + "(" + user.getUsername() + ")");
            entity.setEventSource(DeviceLifeCycleEventEnum.CLOSE.getCode());
            entity.setDescription("设备: " + oldMold.getDeviceName() + "【" + oldMold.getDeviceCode() + "】已关机");
        });

        return Boolean.TRUE;
    }

    /** 多实物操作按同一顺序锁定当前组织设备，等待后重新读取状态及冻结检项。 */
    private void lockPowerResources(String deviceCode, String moldCode) {
        var scope = TpmInspectionAccess.currentOrganization();
        Set<String> codes = new TreeSet<>();
        codes.add(deviceCode);
        if (moldCode != null) {
            codes.add(moldCode);
        }
        for (String code : codes) {
            deviceItems.lockDevice(scope.tenant(), scope.factory(), code);
        }
    }

    private boolean hasPendingPowerTask(MdmDeviceEntity device) {
        return count(new LambdaQueryWrapper<TpmCheckTaskEntity>()
                .eq(TpmCheckTaskEntity::getTenantId, device.getTenantId())
                .eq(TpmCheckTaskEntity::getFactoryCode, device.getFactoryCode())
                .eq(TpmCheckTaskEntity::getDeviceCode, device.getDeviceCode())
                .eq(TpmCheckTaskEntity::getSource, CheckTaskSourceEnum.POWER.getCode())
                .ne(TpmCheckTaskEntity::getState, CheckTaskStateEnum.HANDLE.getCode())) > 0;
    }

    /** 已指派开机任务办结时重新检查本厂的实物、维修、保养和独立点检封锁。 */
    private void requirePowerState(MdmDeviceEntity device) {
        require(Boolean.TRUE.equals(device.getStatus()), "设备已停用或启用状态未知");
        require(Set.of(DeviceStateEnum.IDLE.getCode(), DeviceStateEnum.PAUSE.getCode(), DeviceStateEnum.RUNNING.getCode())
                .contains(Objects.toString(device.getDeviceState(), "")), "设备正在维修、保养、已报废或运行状态未知");
        require(!hasActiveCheckBlock(device), "设备存在未解除的点检生产封锁");
        require(!hasOpenRepairOrMaintenance(device.getTenantId(), device.getFactoryCode(), device.getDeviceCode()),
                "设备存在未完成维修或执行中保养");
    }

    private void requirePowerEligibility(MdmDeviceEntity device) {
        requirePowerState(device);
        require(YesNoEnum.YES.getCode().equals(device.getDeviceUsable()), "设备或模具当前不可用，请核实实物资格");
    }

    /**
     * 实物写入和回包之间可能断线。仅按相同操作者、原请求、实物与本事务点检主键回读一次，
     * 查实后继续提交原检项和履历。查询本身不驱动第二次开机。
     */
    private void applyStationPower(DeviceCheckTaskStartDto dto, MdmDeviceEntity device, MdmDeviceEntity mold,
                                   TpmCheckTaskEntity deviceCheck, TpmCheckTaskEntity moldCheck) {
        var station = new MdmInspectionPowerCommand.Station(dto.getPowerRequestId(), dto.getSourceArrangeId(),
                dto.getWorksiteCode(), deviceCheck.getId(), moldCheck == null ? null : moldCheck.getId());
        var command = new MdmInspectionPowerCommand(resource(device), resource(mold), null, station);
        R<MdmStationPowerProof> reply;
        try {
            reply = remoteDeviceService.applyStationPower(command);
        } catch (RuntimeException unknown) {
            reply = null;
        }
        if (reply == null || !reply.isOk() || reply.getData() == null) {
            reply = remoteDeviceService.stationPowerProof(station.requestId());
        }
        var actual = reply == null || !reply.isOk() ? null : reply.getData();
        require(actual != null && station.requestId().equals(actual.requestId())
                        && String.valueOf(station.arrangeId()).equals(actual.arrangeId())
                        && station.worksiteCode().equals(actual.worksiteCode()) && device.getDeviceCode().equals(actual.deviceCode())
                        && Objects.equals(mold == null ? null : mold.getDeviceCode(), actual.moldCode())
                        && String.valueOf(station.deviceTaskId()).equals(actual.deviceTaskId())
                        && Objects.equals(Objects.toString(station.moldTaskId(), null), actual.moldTaskId()),
                "设备状态回执待核，请按工站原请求查询");
    }

    /** 设备和模具由 MDM 在同一事务核原值、整组写入。结果未知时不对外确认开机。 */
    private void applyPower(MdmDeviceEntity device, MdmDeviceEntity mount, MdmDeviceEntity unmount) {
        var command = new MdmInspectionPowerCommand(resource(device), resource(mount), resource(unmount));
        R<Boolean> reply = remoteDeviceService.applyInspectionPower(command);
        require(reply != null && reply.isOk() && Boolean.TRUE.equals(reply.getData()),
                "开机或换模未取得实物状态回执，请核对原点检与设备状态");
    }

    private MdmInspectionPowerCommand.Resource resource(MdmDeviceEntity device) {
        if (device == null) {
            return null;
        }
        return new MdmInspectionPowerCommand.Resource(device.getId(), device.getDeviceCode(),
                device.getDeviceState(), device.getDeviceUsable());
    }

    /** 只有 MDM 确认本次开机或上模后才登记履历，事件来源主键可定位同号的原点检任务。 */
    private void recordPowerOn(MdmDeviceEntity device, TpmCheckTaskEntity task, MomUser user) {
        eventPublisherUtil.publishDeviceLifeCycleEvent(entity -> {
            entity.setFactoryCode(task.getFactoryCode());
            entity.setDeviceCode(device.getDeviceCode());
            entity.setDeviceName(device.getDeviceName());
            entity.setEventCode("TPI-" + task.getId());
            entity.setOperator(user.getName() + "(" + user.getUsername() + ")");
            entity.setEventSource(DeviceLifeCycleEventEnum.POWER_ON.getCode());
            entity.setDescription("点检单 " + task.getTaskCode() + " 办结，设备已开机");
        });
    }

    private String nextTaskCode() {
        R<String> reply = remoteSeqConfigService.create("device_check_task");
        require(reply != null && reply.isOk() && StrUtil.isNotBlank(reply.getData()), "点检任务编码生成失败");
        return reply.getData();
    }

    /**
     * 现场开机/换模与后台任务共用同一套服务端判定，客户端只允许提交结果和备注。
     */
    private TpmCheckTaskEntity executeImmediateCheck(MdmDeviceEntity device,
                                                     List<TpmCheckTaskDetailsEntity> submitted,
                                                     MomUser user) {
        require(CollUtil.isNotEmpty(submitted), "设备[" + device.getDeviceCode() + "]点检结果不能为空");
        List<TpmDeviceItemEntity> items = spotItems(device);
        require(submitted.stream().allMatch(item -> item != null && StrUtil.isNotBlank(item.getItemCode())),
                "现场点检结果缺少项目编码，请重新读取");
        Map<String, TpmCheckTaskDetailsEntity> inputByCode = submitted.stream()
                .collect(Collectors.toMap(item -> item.getItemCode().trim(), Function.identity(),
                        (left, right) -> {
                            throw new CheckedException("现场点检结果存在重复项目编码");
                        }));
        require(inputByCode.size() == items.size() && items.stream().allMatch(item -> inputByCode.containsKey(item.getCode())),
                "现场点检结果与设备当前绑定项目不一致，请刷新后重新点检");
        String taskCode = nextTaskCode();
        TpmCheckTaskEntity task = new TpmCheckTaskEntity();
        task.setTaskCode(taskCode);
        task.setType(CheckTypeEnum.SPOT.getCode());
        task.setSource(CheckTaskSourceEnum.POWER.getCode());
        task.setTenantId(device.getTenantId());
        task.setFactoryCode(device.getFactoryCode());
        task.setDeviceCode(device.getDeviceCode());
        task.setDeviceName(device.getDeviceName());
        task.setState(CheckTaskStateEnum.ASSIGNED.getCode());
        task.setHandlePersonCode(user.getUsername());
        task.setHandlePersonName(user.getName());
        require(this.save(task), "现场点检任务保存失败");
        List<TpmCheckTaskDetailsEntity> details = new ArrayList<>();
        for (TpmDeviceItemEntity item : items) {
            TpmCheckTaskDetailsEntity input = inputByCode.get(item.getCode());
            require(input != null && StrUtil.isNotBlank(input.getResult()),
                    "点检项目[" + item.getName() + "]尚未填写结果");
            TpmCheckTaskDetailsEntity detail = new TpmCheckTaskDetailsEntity();
            BeanUtils.copyProperties(item, detail, "id");
            detail.setItemCode(item.getCode());
            detail.setItemName(item.getName());
            detail.setResult(input.getResult());
            detail.setRemark(input.getRemark());
            details.add(detail);
        }
		tpmCheckTaskDetailsService.saveForTask(task, details);
        task.setDetailsList(details);
        task.setBlockReason("开机/换模点检不合格，系统按点检项目冻结规则实施生产封锁");
        completeInspection(task, false);
        return this.getById(task.getId());
    }

    /** 取设备实物所属组织的生效点检标准，同一编码有多条时无法逐项判定。 */
    private List<TpmDeviceItemEntity> spotItems(MdmDeviceEntity device) {
        var items = deviceItems.forDevice(device.getTenantId(), device.getFactoryCode(),
                device.getDeviceCode(), CheckTypeEnum.SPOT.getCode());
        require(!items.isEmpty(), "当前工厂的设备未绑定点检项目");
        Set<String> codes = new HashSet<>();
        for (var item : items) {
            require(StrUtil.isNotBlank(item.getCode()) && codes.add(item.getCode()), "设备点检项目编码重复或缺失，请核对绑定");
        }
        return items;
    }

    private void evaluate(TpmCheckTaskDetailsEntity detail) {
        if (StrUtil.isBlank(detail.getResult())) {
            detail.setJudgeResult(null);
            return;
        }
        if (YesNoEnum.NO.getCode().equals(detail.getJudgeType())) {
            require(List.of(CheckJudgeTypeEnum.OK.getCode(), "NG").contains(detail.getResult()),
                    "点检项[" + detail.getItemName() + "]只能选择合格或不合格");
            detail.setJudgeResult(CheckJudgeTypeEnum.OK.getCode().equals(detail.getResult())
                    ? YesOrNoStateEnum.YES.getCode() : YesOrNoStateEnum.NO.getCode());
            return;
        }
        if (YesNoEnum.YES.getCode().equals(detail.getJudgeType())) {
            require(detail.getStandardMin() != null && detail.getStandardMax() != null,
                    "点检项[" + detail.getItemName() + "]缺少上下限标准");
            require(detail.getStandardMax().compareTo(detail.getStandardMin()) >= 0,
                    "点检项[" + detail.getItemName() + "]上下限标准无效");
            try {
                BigDecimal value = new BigDecimal(detail.getResult());
                detail.setJudgeResult(value.compareTo(detail.getStandardMax()) <= 0
                        && value.compareTo(detail.getStandardMin()) >= 0
                        ? YesOrNoStateEnum.YES.getCode() : YesOrNoStateEnum.NO.getCode());
            } catch (NumberFormatException ex) {
                throw new CheckedException("点检项[" + detail.getItemName() + "]的结果必须是合法数值");
            }
            return;
        }
        throw new CheckedException("点检项[" + detail.getItemName() + "]的判断类型不受支持");
    }

    private String normalizedFailureAction(TpmCheckTaskDetailsEntity detail) {
        return CheckFailureActionEnum.supports(detail.getFailureAction())
                ? detail.getFailureAction() : CheckFailureActionEnum.WARN.getCode();
    }

    private boolean hasActiveCheckBlock(MdmDeviceEntity device) {
        return this.count(new LambdaQueryWrapper<TpmCheckTaskEntity>()
                .eq(TpmCheckTaskEntity::getTenantId, device.getTenantId())
                .eq(TpmCheckTaskEntity::getFactoryCode, device.getFactoryCode())
                .eq(TpmCheckTaskEntity::getDeviceCode, device.getDeviceCode())
                .eq(TpmCheckTaskEntity::getBlockStatus, "BLOCKED")) > 0;
    }

    private boolean hasOtherActiveBlock(TpmCheckTaskEntity task) {
        return this.count(new LambdaQueryWrapper<TpmCheckTaskEntity>()
                .eq(TpmCheckTaskEntity::getTenantId, task.getTenantId())
                .eq(TpmCheckTaskEntity::getFactoryCode, task.getFactoryCode())
                .eq(TpmCheckTaskEntity::getDeviceCode, task.getDeviceCode())
                .eq(TpmCheckTaskEntity::getBlockStatus, "BLOCKED")
                .ne(TpmCheckTaskEntity::getId, task.getId())) > 0;
    }

    private boolean hasOpenRepairOrMaintenance(Long tenant, String factory, String code) {
        long repairCount = tpmRepairTaskMapper.selectCount(new LambdaQueryWrapper<TpmRepairTaskEntity>()
                .eq(TpmRepairTaskEntity::getTenantId, tenant)
                .eq(TpmRepairTaskEntity::getFactoryCode, factory)
                .eq(TpmRepairTaskEntity::getDeviceCode, code)
                .eq(TpmRepairTaskEntity::getState, RepairStateEnum.CREATE.getCode()));
        long maintenanceCount = tpmMaintenanceTaskMapper.selectCount(new LambdaQueryWrapper<TpmMaintenanceTaskEntity>()
                .eq(TpmMaintenanceTaskEntity::getTenantId, tenant)
                .eq(TpmMaintenanceTaskEntity::getFactoryCode, factory)
                .eq(TpmMaintenanceTaskEntity::getDeviceCode, code)
                .eq(TpmMaintenanceTaskEntity::getState, MaintenanceTaskStateEnum.ING.getCode()));
        return repairCount > 0 || maintenanceCount > 0;
    }

    private void updateDevice(MdmDeviceEntity device, String message) {
        R<Boolean> response = remoteDeviceService.updateById(device);
        require(response != null && Objects.equals(CommonConstants.SUCCESS, response.getCode())
                && Boolean.TRUE.equals(response.getData()), message);
    }


}
