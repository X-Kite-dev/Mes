package com.kitex.mom.tpm.service.impl;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.ObjectUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.kitex.common.core.util.R;
import com.kitex.common.security.service.MomUser;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mdm.entity.MdmDeviceEntity;
import com.kitex.mom.mdm.enums.DeviceStateEnum;
import com.kitex.mom.mdm.enums.DeviceUsableEnum;
import com.kitex.mom.mdm.feign.RemoteDeviceService;
import com.kitex.mom.tpm.entity.*;
import com.kitex.mom.tpm.enums.*;
import com.kitex.mom.tpm.event.EventPublisherUtil;
import com.kitex.mom.tpm.mapper.TpmScrapApplyMapper;
import com.kitex.mom.tpm.service.*;
import lombok.AllArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 设备报废申请表
 *
 * @author kitex
 * @date 2025-02-21 11:34:10
 */
@Service
@AllArgsConstructor
public class TpmScrapApplyServiceImpl extends ServiceImpl<TpmScrapApplyMapper, TpmScrapApplyEntity> implements TpmScrapApplyService {

    private final RemoteDeviceService remoteDeviceService;
    private final TpmScrapRecordService tpmScrapRecordService;
    private final TpmMaintenancePlanService tpmMaintenancePlanService;
    private final TpmMaintenancePlanDetailsService tpmMaintenancePlanDetailsService;
    private final TpmMaintenanceTaskService tpmMaintenanceTaskService;
    private final TpmMaintenanceTaskDetailsService tpmMaintenanceTaskDetailsService;
    private final TpmRepairTaskService tpmRepairTaskService;
    private final TpmRepairTaskDetailsService tpmRepairTaskDetailsService;
    private final TpmCheckPlanService tpmCheckPlanService;
    private final TpmCheckTaskService tpmCheckTaskService;
    private final TpmCheckTaskDetailsService tpmCheckTaskDetailsService;
	private final TpmInspectionAccess inspectionAccess;
    private final EventPublisherUtil eventPublisherUtil;
    private final TpmDeviceMoldRelaService tpmDeviceMoldRelaService;
    private final TpmPlanEventOutboxService tpmPlanEventOutboxService;

    @Override
    public Boolean saveApply(TpmScrapApplyEntity tpmScrapApply) {
        LocalDate now = LocalDate.now();
        List<MdmDeviceEntity> deviceList = remoteDeviceService.getAllMdmDeviceList().getData();
        if (CollUtil.isEmpty(deviceList)) {
            throw new RuntimeException("访问设备数据失败，请授权或检查服务是否运行!");
        }
        List<String> deviceCodeList = Arrays.asList(tpmScrapApply.getDeviceCode().split(","));
        Map<String, MdmDeviceEntity> deviceMap = deviceList.stream().filter(item -> deviceCodeList.contains(item.getDeviceCode()))
                .collect(Collectors.toMap(MdmDeviceEntity::getDeviceCode, Function.identity(), (k1, k2) -> k1));
        List<TpmScrapApplyEntity> applyList = new ArrayList<>();
        deviceCodeList.forEach(item -> {
            MdmDeviceEntity mdmDevice = deviceMap.get(item);
            TpmScrapApplyEntity apply = new TpmScrapApplyEntity();
            BeanUtils.copyProperties(tpmScrapApply, apply, "id");
            apply.setDeviceCode(item);
            apply.setDeviceName(ObjectUtil.isNotEmpty(mdmDevice) ? mdmDevice.getDeviceName() : null);
            apply.setApplyTime(now);
            apply.setClassCode(ObjectUtil.isNotEmpty(mdmDevice) ? mdmDevice.getClassCode() : null);
            apply.setClassName(ObjectUtil.isNotEmpty(mdmDevice) ? mdmDevice.getClassName() : null);
            apply.setState(ScrapStateEnum.CREATE.getCode());
            applyList.add(apply);
        });
        return this.saveBatch(applyList);
    }


    /**
     * 批量通过 、作废
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public Boolean handle(List<Long> toList, String type) {
        if (CollUtil.isEmpty(toList) || (!ScrapStateEnum.PASS.getCode().equals(type)
                && !ScrapStateEnum.CANCEL.getCode().equals(type))) {
            throw new RuntimeException("报废审批对象或审批动作无效！");
        }
		boolean approving = ScrapStateEnum.PASS.getCode().equals(type);
		var scope = approving ? inspectionAccess.current(true) : null;
        Set<Long> requestedIds = new HashSet<>(toList);
        MomUser user = SecurityUtils.getUser();
        LocalDateTime timeNow = LocalDateTime.now();
        LocalDate dateNow = LocalDate.now();
		var applications = new LambdaQueryWrapper<TpmScrapApplyEntity>()
				.in(TpmScrapApplyEntity::getId, requestedIds);
		if (scope != null) {
			applications.eq(TpmScrapApplyEntity::getTenantId, scope.tenant())
					.eq(TpmScrapApplyEntity::getFactoryCode, scope.factory());
		}
		List<TpmScrapApplyEntity> applyList = this.list(applications.last("FOR UPDATE"));
        if (applyList.size() != requestedIds.size()) {
            throw new RuntimeException("部分报废申请不存在、已删除或超出当前数据范围！");
        }
        if (applyList.stream().anyMatch(item -> !ScrapStateEnum.CREATE.getCode().equals(item.getState()))) {
            throw new RuntimeException("仅待审批的报废申请允许通过或作废，禁止重复处理！");
        }
        applyList.forEach(item -> {
            item.setReviewerCode(user.getUsername());
            item.setReviewerName(user.getName());
            item.setReviewerTime(timeNow);
        });

		if (scope != null) {
            List<String> deviceCodeList = applyList.stream().map(TpmScrapApplyEntity::getDeviceCode).toList();

            //查询设备
			List<MdmDeviceEntity> deviceList = new ArrayList<>(
					inspectionAccess.requireDevices(scope, deviceCodeList).values());
            deviceList.forEach(item -> {
                item.setDeviceUsable(DeviceUsableEnum.NO.getCode());
                item.setDeviceState(DeviceStateEnum.SCRAP.getCode());
                item.setStatus(false);
            });
            MdmDeviceEntity mdmDevice = new MdmDeviceEntity();
            mdmDevice.setDeviceList(deviceList);
            R<Boolean> deviceUpdateResponse = remoteDeviceService.updateBatchById(mdmDevice);
            if (deviceUpdateResponse == null || !deviceUpdateResponse.isOk()
                    || !Boolean.TRUE.equals(deviceUpdateResponse.getData())) {
                throw new RuntimeException("设备报废状态回写失败，本次审批已回滚！");
            }
            applyList.forEach(item -> {
                eventPublisherUtil.publishDeviceLifeCycleEvent(entity -> {
                    entity.setDeviceCode(item.getDeviceCode());
                    entity.setDeviceName(item.getDeviceName());
                    entity.setEventCode(item.getApplyCode());
                    entity.setOperator(user.getName() + "(" + user.getUsername() + ")");
                    entity.setEventSource(DeviceLifeCycleEventEnum.SCRAP.getCode());
                    entity.setDescription("设备: " + item.getDeviceName() + "【" + item.getDeviceCode() + "】已报废,报废申请单号为【" + item.getApplyCode() + "】");
                });
            });

            //创建报废记录
            List<TpmScrapRecordEntity> recordList = new ArrayList<>();
            applyList.forEach(item -> {
                item.setScrapTime(dateNow);
                item.setState(ScrapStateEnum.PASS.getCode());

                TpmScrapRecordEntity record = new TpmScrapRecordEntity();
                BeanUtils.copyProperties(item, record, "id");
                record.setScrapTime(dateNow);
                record.setScrapReason(item.getApplyReason());
                recordList.add(record);
            });
            tpmScrapRecordService.saveBatch(recordList);
            // 报废审批事实与本地Outbox同事务落库；永久停机不虚构恢复时间，由工作台补替代产能窗口。
            applyList.forEach(tpmPlanEventOutboxService::enqueueScrapUnavailable);

            //废除设备的所有信息
            //如果被绑定到模具上，删除绑定关系
            tpmDeviceMoldRelaService.removeByMoldCodes(deviceCodeList);


            //保养计划、未执行和处理中的任务
            List<TpmMaintenancePlanEntity> maintenancePlanEntities = tpmMaintenancePlanService.list(new LambdaQueryWrapper<TpmMaintenancePlanEntity>()
                    .in(TpmMaintenancePlanEntity::getDeviceCode, deviceCodeList));
            tpmMaintenancePlanService.removeBatchByIds(maintenancePlanEntities);
            List<Long> mpIds = maintenancePlanEntities.stream().map(TpmMaintenancePlanEntity::getId).toList();
            if (CollUtil.isNotEmpty(mpIds)) {
                tpmMaintenancePlanDetailsService.remove(new LambdaQueryWrapper<TpmMaintenancePlanDetailsEntity>()
                        .in(TpmMaintenancePlanDetailsEntity::getPlanId, mpIds));
            }
            List<TpmMaintenanceTaskEntity> mainTaskList = tpmMaintenanceTaskService.list(new LambdaQueryWrapper<TpmMaintenanceTaskEntity>()
                    .in(TpmMaintenanceTaskEntity::getDeviceCode, deviceCodeList)
                    .and(wq -> wq.eq(TpmMaintenanceTaskEntity::getState, MaintenanceTaskStateEnum.WAIT.getCode())
                            .or().eq(TpmMaintenanceTaskEntity::getState, MaintenanceTaskStateEnum.ING.getCode())));
            tpmMaintenanceTaskService.removeBatchByIds(mainTaskList);
            List<String> mtCodes = mainTaskList.stream().map(TpmMaintenanceTaskEntity::getTaskCode).toList();
            if (CollUtil.isNotEmpty(mtCodes)) {
                tpmMaintenanceTaskDetailsService.remove(new LambdaQueryWrapper<TpmMaintenanceTaskDetailsEntity>()
                        .in(TpmMaintenanceTaskDetailsEntity::getTaskCode, mtCodes));
            }
            //未执行和处理中的维修任务
            List<TpmRepairTaskEntity> repairTaskList = tpmRepairTaskService.list(new LambdaQueryWrapper<TpmRepairTaskEntity>()
                    .in(TpmRepairTaskEntity::getDeviceCode, deviceCodeList)
                    .eq(TpmRepairTaskEntity::getState, RepairStateEnum.CREATE.getCode()));
            tpmRepairTaskService.removeBatchByIds(repairTaskList);
            List<String> rtCodes = repairTaskList.stream().map(TpmRepairTaskEntity::getTaskCode).toList();
            if (CollUtil.isNotEmpty(rtCodes)) {
                tpmRepairTaskDetailsService.remove(new LambdaQueryWrapper<TpmRepairTaskDetailsEntity>()
                        .in(TpmRepairTaskDetailsEntity::getTaskCode, rtCodes));
            }
			// 锁定本厂未完成的原任务，避免报废与任务办结并发时误删已经出具记录的检项。
			tpmCheckPlanService.remove(new LambdaQueryWrapper<TpmCheckPlanEntity>()
					.eq(TpmCheckPlanEntity::getTenantId, scope.tenant())
					.eq(TpmCheckPlanEntity::getFactoryCode, scope.factory())
					.in(TpmCheckPlanEntity::getDeviceCode, deviceCodeList));
			List<Long> taskIds = tpmCheckTaskService.list(new LambdaQueryWrapper<TpmCheckTaskEntity>()
					.eq(TpmCheckTaskEntity::getTenantId, scope.tenant())
					.eq(TpmCheckTaskEntity::getFactoryCode, scope.factory())
					.in(TpmCheckTaskEntity::getDeviceCode, deviceCodeList)
					.in(TpmCheckTaskEntity::getState, CheckTaskStateEnum.WAIT.getCode(),
							CheckTaskStateEnum.ASSIGNED.getCode(), CheckTaskStateEnum.ING.getCode())
					.orderByAsc(TpmCheckTaskEntity::getId).last("FOR UPDATE"))
					.stream().map(TpmCheckTaskEntity::getId).toList();
			if (!taskIds.isEmpty()) {
				tpmCheckTaskDetailsService.remove(new LambdaQueryWrapper<TpmCheckTaskDetailsEntity>()
						.in(TpmCheckTaskDetailsEntity::getTaskId, taskIds));
				tpmCheckTaskService.removeBatchByIds(taskIds);
			}
        }
        if (type.equals(ScrapStateEnum.CANCEL.getCode())) {
            applyList.forEach(item -> {
                item.setState(ScrapStateEnum.CANCEL.getCode());
            });
        }
        return this.updateBatchById(applyList);
    }
}
