package com.kitex.mom.tpm.service.impl;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.ObjectUtil;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.kitex.common.core.constant.enums.YesNoEnum;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.common.excel.vo.ErrorMessage;
import com.kitex.common.security.service.MomUser;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.common.barcode.api.feign.RemotePrintService;
import com.kitex.mom.common.barcode.dto.req.PreviewObj;
import com.kitex.mom.common.barcode.dto.req.PrintReq;
import com.kitex.mom.mdm.entity.MdmDeviceClassEntity;
import com.kitex.mom.mdm.entity.MdmDeviceEntity;
import com.kitex.mom.mdm.enums.DeviceStateEnum;
import com.kitex.mom.mdm.feign.RemoteDeviceClassService;
import com.kitex.mom.mdm.feign.RemoteDeviceService;
import com.kitex.mom.tpm.entity.TpmMaintenancePlanEntity;
import com.kitex.mom.tpm.enums.DeviceLifeCycleEventEnum;
import com.kitex.mom.tpm.event.EventPublisherUtil;
import com.kitex.mom.tpm.mapper.TpmDeviceItemMapper;
import com.kitex.mom.tpm.service.*;
import com.kitex.mom.tpm.vo.MdmDeviceExcelVO;
import lombok.AllArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.BindingResult;

import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 设备台账
 *
 * @author kitex
 * @date 2025-02-06 15:04:12
 */
@Service
@AllArgsConstructor
public class TpmDeviceBaseServiceImpl implements TpmDeviceBaseService {

    private final RemoteDeviceService remoteDeviceService;
    private final RemoteDeviceClassService remoteDeviceClassService;
    private final TpmMaintenancePlanService tpmMaintenancePlanService;
    private final TpmMaintenanceTaskService tpmMaintenanceTaskService;
    private final TpmRepairTaskService tpmRepairTaskService;
    private final TpmDeviceItemMapper deviceItems;
    private final TpmInspectionAccess inspectionAccess;
    private final EventPublisherUtil eventPublisherUtil;
    private final RemotePrintService remotePrintService;
    private final TpmEventRecordService eventRecordService;

    @Override
    public Page<MdmDeviceEntity> getAllPage(Page toMpPage, MdmDeviceEntity mdmDeviceEntity) {
        return remoteDeviceService.getAllPage((int) toMpPage.getCurrent(), (int) toMpPage.getSize(), mdmDeviceEntity).getData();
    }

    @Override
    public Map<Integer, Long> getCount(MdmDeviceEntity mdmDeviceEntity) {
        return remoteDeviceService.getCount(mdmDeviceEntity).getData();
    }

    @Override
    public Page<MdmDeviceEntity> page(Page toMpPage, MdmDeviceEntity mdmDeviceEntity) {
        return remoteDeviceService.getMdmDevicePage((int) toMpPage.getCurrent(), (int) toMpPage.getSize(), mdmDeviceEntity).getData();
    }

    @Override
    public MdmDeviceEntity getById(Long id) {
        var scope = inspectionAccess.current(false);
        R<MdmDeviceEntity> receipt = remoteDeviceService.getById(id);
        if (receipt == null || !receipt.isOk() || receipt.getData() == null || !id.equals(receipt.getData().getId())
                || !scope.tenant().equals(receipt.getData().getTenantId())
                || !scope.factory().equals(receipt.getData().getFactoryCode())) {
            throw new CheckedException("设备主档不可读或已离开当前工厂");
        }
        return receipt.getData();
    }

    @Override
    public List<MdmDeviceClassEntity> getDevice() {
        R<List<MdmDeviceClassEntity>> results = remoteDeviceClassService.getDeviceClassTreeList();
        if (results.getCode() != 0) {
            throw new RuntimeException("获取设备分类信息错误，请维护或授权设备分类权限！");
        }
        return results.getData();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Boolean updateById(MdmDeviceEntity mdmDeviceEntity) {
        var scope = inspectionAccess.current(true);
        String code = mdmDeviceEntity.getDeviceCode();
        var current = inspectionAccess.requireDevices(scope, Collections.singletonList(code)).get(code);
        if (!Objects.equals(current.getId(), mdmDeviceEntity.getId())) {
            throw new CheckedException("设备编码与原主档不一致，请重新打开当前设备");
        }
        mdmDeviceEntity.setTenantId(scope.tenant());
        mdmDeviceEntity.setFactoryCode(scope.factory());
        R<Boolean> receipt = remoteDeviceService.updateById(mdmDeviceEntity);
        if (receipt == null || !receipt.isOk() || !Boolean.TRUE.equals(receipt.getData())) {
            throw new CheckedException("未取得设备主档的修改回执，请重新核对");
        }
        //更改信息时，同时修改保养计划信息
        tpmMaintenancePlanService.update(new UpdateWrapper<TpmMaintenancePlanEntity>().lambda()
                .set(TpmMaintenancePlanEntity::getDeviceName, mdmDeviceEntity.getDeviceName())
                .set(TpmMaintenancePlanEntity::getDeviceClass, mdmDeviceEntity.getClassCode())
                .eq(TpmMaintenancePlanEntity::getTenantId, scope.tenant())
                .eq(TpmMaintenancePlanEntity::getFactoryCode, scope.factory())
                .eq(TpmMaintenancePlanEntity::getDeviceCode, code));
        return Boolean.TRUE;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Boolean removeBatchByIds(Long[] ids) {
        var scope = inspectionAccess.current(true);
        if (ids == null || ids.length == 0 || Arrays.stream(ids).anyMatch(id -> id == null || id <= 0)) {
            throw new CheckedException("请选择当前工厂的设备");
        }
        Set<Long> requested = new HashSet<>(Arrays.asList(ids));
        var receipt = remoteDeviceService.getAllMdmDeviceList();
        if (receipt == null || !receipt.isOk() || receipt.getData() == null) {
            throw new CheckedException("无法读取待删除设备的主档");
        }
        List<MdmDeviceEntity> selected = receipt.getData().stream()
                .filter(row -> requested.contains(row.getId()) && scope.tenant().equals(row.getTenantId())
                        && scope.factory().equals(row.getFactoryCode())).toList();
        if (selected.size() != requested.size()) {
            throw new CheckedException("所选设备已变更或不属于当前工厂");
        }
        List<String> codes = selected.stream().map(MdmDeviceEntity::getDeviceCode).distinct().sorted().toList();
        for (String code : codes) {
            deviceItems.lockDevice(scope.tenant(), scope.factory(), code);
        }
        inspectionAccess.requireDevices(scope, codes);
        // 本地清理先置于待提交事务，MDM 未确认删除时一并回滚。
        tpmMaintenancePlanService.remove(new LambdaQueryWrapper<TpmMaintenancePlanEntity>()
                .eq(TpmMaintenancePlanEntity::getTenantId, scope.tenant())
                .eq(TpmMaintenancePlanEntity::getFactoryCode, scope.factory())
                .in(TpmMaintenancePlanEntity::getDeviceCode, codes));
        deviceItems.deleteBindings(scope.tenant(), scope.factory(), null, codes);
        R<Boolean> removed = remoteDeviceService.removeById(ids);
        if (removed == null || !removed.isOk() || !Boolean.TRUE.equals(removed.getData())) {
            throw new CheckedException("未取得设备主档删除回执，请核对原设备");
        }
        return Boolean.TRUE;
    }

    @Override
    public Boolean saveDevice(MdmDeviceEntity mdmDevice) {
        MomUser user = SecurityUtils.getUser();
        eventPublisherUtil.publishDeviceLifeCycleEvent(entity -> {
            entity.setDeviceCode(mdmDevice.getDeviceCode());
            entity.setDeviceName(mdmDevice.getDeviceName());
            entity.setEventCode(null);
            entity.setOperator(user.getName() + "(" + user.getUsername() + ")");
            entity.setEventSource(DeviceLifeCycleEventEnum.ADD.getCode());
            entity.setDescription("设备: " + mdmDevice.getDeviceName() + "【" + mdmDevice.getDeviceCode() + "】被创建");
        });
        return remoteDeviceService.save(mdmDevice).getData();
    }

    @Override
    public R importExcel(List<MdmDeviceExcelVO> mdmDeviceList, BindingResult bindingResult, String factoryCode) {
        List<ErrorMessage> errorMessageList = (List<ErrorMessage>) bindingResult.getTarget();
        //纠正行号错误
        if (CollUtil.isNotEmpty(errorMessageList)) {
            errorMessageList.forEach(item -> {
                item.setLineNum(item.getLineNum() + 1);
            });
        }

        //获取数据库所有的数据进行比对
        R<List<MdmDeviceEntity>> allMdmDeviceList = remoteDeviceService.getAllMdmDeviceList();
        if (allMdmDeviceList.getCode() != 0) {
            throw new RuntimeException("访问设备数据失败，请授权或检查主数据服务是否运行!");
        }
        Map<String, MdmDeviceEntity> mdmDeviceMap = allMdmDeviceList.getData()
                .stream()
                .collect(Collectors.toMap(MdmDeviceEntity::getDeviceCode, Function.identity(), (a, b) -> a));
        //获取设备分类数据
        R<List<MdmDeviceClassEntity>> mdmDeviceClassList = remoteDeviceClassService.getMdmDeviceClassList();
        if (mdmDeviceClassList.getCode() != 0) {
            throw new RuntimeException("访问设备分类数据失败，请授权或检查主数据服务是否运行!");
        }
        Map<String, MdmDeviceClassEntity> mdmDeviceClassEntityMap = mdmDeviceClassList.getData()
                .stream()
                .collect(Collectors.toMap(MdmDeviceClassEntity::getName, Function.identity(), (a, b) -> a));


        Map<String, List<MdmDeviceExcelVO>> importDeviceMap = mdmDeviceList.stream().collect(Collectors.groupingBy(MdmDeviceExcelVO::getDeviceCode, Collectors.toList()));

        //1.校验数据库编码是否重复  2.校验导入数据中设备编码是否重复 3.校验设备分类是否合法
        for (MdmDeviceExcelVO mdmDevice : mdmDeviceList) {
            Set<String> errorMsg = new HashSet<>();
            if (mdmDeviceMap.containsKey(mdmDevice.getDeviceCode().trim())) {
                errorMsg.add("数据库存在设备编码为：" + mdmDevice.getDeviceCode() + " 的设备！");
            }
            MdmDeviceClassEntity mdmDeviceClassEntity = mdmDeviceClassEntityMap.get(mdmDevice.getClassName());
            if (ObjectUtil.isNotEmpty(mdmDeviceClassEntity)) {
                mdmDevice.setClassCode(mdmDeviceClassEntity.getCode());
                mdmDevice.setClassName(mdmDeviceClassEntity.getName());
            } else {
                errorMsg.add("设备分类：" + mdmDevice.getClassName() + " 不存在!");
            }
            List<MdmDeviceExcelVO> mdmDeviceExcelVOS = importDeviceMap.get(mdmDevice.getDeviceCode());
            if (mdmDeviceExcelVOS.size() > 1) {
                errorMsg.add("导入数据中存在重复的设备编码为：" + mdmDevice.getDeviceCode() + " 的设备！");
            }

            if (CollUtil.isNotEmpty(errorMsg)) {
                errorMessageList.add(new ErrorMessage(mdmDevice.getLineNum() + 1, errorMsg));
            }
        }
        if (CollUtil.isNotEmpty(errorMessageList)) {
            return R.failed(errorMessageList);
        }

        List<MdmDeviceEntity> saveList = mdmDeviceList.stream().map(item -> {
            MdmDeviceEntity entity = new MdmDeviceEntity();
            BeanUtils.copyProperties(item, entity);
            entity.setStatus(true);
            entity.setDeviceState(DeviceStateEnum.IDLE.getCode());
            entity.setDeviceUsable(YesNoEnum.YES.getCode());
            entity.setFactoryCode(factoryCode);
            return entity;
        }).collect(Collectors.toList());

        // 保存信息
        remoteDeviceService.saveBatch(saveList);
        //构建设备生命周期事件
        MomUser user = SecurityUtils.getUser();
        for (MdmDeviceEntity mdmDevice : saveList) {
            eventPublisherUtil.publishDeviceLifeCycleEvent(entity -> {
                entity.setDeviceCode(mdmDevice.getDeviceCode());
                entity.setDeviceName(mdmDevice.getDeviceName());
                entity.setEventCode(null);
                entity.setOperator(user.getName() + "(" + user.getUsername() + ")");
                entity.setEventSource(DeviceLifeCycleEventEnum.ADD.getCode());
                entity.setDescription("设备: " + mdmDevice.getDeviceName() + "【" + mdmDevice.getDeviceCode() + "】被创建");
            });
        }
        return R.ok(null, "导入成功");
    }


    private MdmDeviceEntity getDevice(String deviceCode) {
        MdmDeviceEntity mdmDevice = new MdmDeviceEntity();
        mdmDevice.setDeviceCode(deviceCode);
        R<MdmDeviceEntity> data = remoteDeviceService.getDetails(mdmDevice);
        if (data.getCode() != 0) {
            throw new RuntimeException("访问设备数据失败，请授权或者检查主数据服务是否运行！");
        }
        if (ObjectUtil.isEmpty(data.getData())) {
            throw new RuntimeException("查询设备为空！");
        }
        return data.getData();
    }

    private void publish(MdmDeviceEntity device, MomUser user) {
        eventPublisherUtil.publishDeviceLifeCycleEvent(entity -> {
            entity.setDeviceCode(device.getDeviceCode());
            entity.setDeviceName(device.getDeviceName());
            entity.setEventCode(null);
            entity.setOperator(user.getName() + "(" + user.getUsername() + ")");
            entity.setEventSource(DeviceLifeCycleEventEnum.CLOSE.getCode());
            entity.setDescription("设备: " + device.getDeviceName() + "【" + device.getDeviceCode() + "】已关机");
        });
    }


    @Override
    @Transactional(rollbackFor = Exception.class)
    public Boolean devicePause(String deviceCode, String moldCode) {
        var c = new com.kitex.mom.tpm.dto.TpmDevicePauseCommand();
        c.setRequestId(UUID.randomUUID().toString());
        c.setDeviceCode(deviceCode);
        c.setMoldCode(moldCode);
        c.setReason("TPM生产暂停联动；只调整业务运行状态，不解除设备资格封锁，不代表硬件停机");
        devicePauseReceipt(c);
        return Boolean.TRUE;
    }

    @Override
    public com.kitex.mom.tpm.dto.TpmDevicePauseReceipt devicePauseReceipt(com.kitex.mom.tpm.dto.TpmDevicePauseCommand c) {
        return deviceStateReceipt(c, false);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public com.kitex.mom.tpm.dto.TpmDevicePauseReceipt deviceCloseReceipt(com.kitex.mom.tpm.dto.TpmDevicePauseCommand c) {
        var receipt = deviceStateReceipt(c, true);
        var rows = JSONUtil.parseArray(receipt.getEvidenceJson());
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.getJSONObject(i);
            if (!"TRANSITION".equals(row.getStr("mode"))) continue;
            var after = row.getJSONObject("after");
            String key = "MDM-CLOSE:" + receipt.getId() + ":" + after.getStr("id");
            var query = new LambdaQueryWrapper<com.kitex.mom.tpm.entity.TpmEventRecordEntity>()
                    .eq(com.kitex.mom.tpm.entity.TpmEventRecordEntity::getFactoryCode, receipt.getFactoryCode())
                    .eq(com.kitex.mom.tpm.entity.TpmEventRecordEntity::getEventCode, key);
            var existing = eventRecordService.list(query);
            if (!existing.isEmpty()) {
                if (existing.size() != 1 || !Objects.equals(after.getStr("deviceCode"), existing.get(0).getDeviceCode())
                        || !DeviceLifeCycleEventEnum.CLOSE.getCode().equals(existing.get(0).getEventSource()))
                    throw new com.kitex.common.core.exception.CheckedException("设备结束运行履历与MDM回执冲突，须核对");
                continue;
            }
            var event = new com.kitex.mom.tpm.entity.TpmEventRecordEntity();
            event.setEventCode(key);
            event.setFactoryCode(receipt.getFactoryCode());
            event.setDeviceCode(after.getStr("deviceCode"));
            event.setDeviceName(after.getStr("deviceCode"));
            event.setEventSource(DeviceLifeCycleEventEnum.CLOSE.getCode());
            event.setOperator(SecurityUtils.getUser().getUsername());
            event.setOccurredAt(receipt.getRecordedTime());
            event.setDescription("设备业务状态转为空闲；MDM回执=" + receipt.getId() + "；请求=" + receipt.getRequestId() + "；不代表硬件已停机，原可用性与维修资格不变");
            if (!eventRecordService.save(event))
                throw new com.kitex.common.core.exception.CheckedException("MDM已提交但TPM状态履历保存失败，请沿原请求重试");
        }
        return receipt;
    }

    private com.kitex.mom.tpm.dto.TpmDevicePauseReceipt deviceStateReceipt(com.kitex.mom.tpm.dto.TpmDevicePauseCommand c, boolean closing) {
        if (c == null) throw new com.kitex.common.core.exception.CheckedException("暂停命令不能为空");
        String deviceCode = c.getDeviceCode(), moldCode = c.getMoldCode();
        var command = new com.kitex.mom.mdm.dto.MdmDevicePauseCommand();
        command.setRequestId(c.getRequestId());
        command.setDeviceCode(deviceCode);
        command.setMoldCode(moldCode);
        command.setReason(c.getReason());
        var response = closing ? remoteDeviceService.controlledClose(command) : remoteDeviceService.controlledPause(command);
        if (response == null || !response.isOk() || response.getData() == null
                || response.getData().getId() == null || !Objects.equals(command.getRequestId(), response.getData().getRequestId())
                || !Objects.equals(com.kitex.common.data.tenant.TenantContextHolder.getTenantId(), response.getData().getTenantId())
                || !Objects.equals(com.kitex.common.data.orgFilter.FactoryContextHolder.getFactoryCode(), response.getData().getFactoryCode())
                || !Objects.equals(deviceCode == null ? null : deviceCode.trim(), response.getData().getDeviceCode())
                || !Objects.equals(cn.hutool.core.util.StrUtil.trimToNull(moldCode), response.getData().getMoldCode())) {
            throw new com.kitex.common.core.exception.CheckedException("设备暂停未取得匹配的MDM永久回执；结果可能不确定，请核对后重试");
        }
        var r = response.getData();
        if (closing && r.getCreateTime() == null)
            throw new com.kitex.common.core.exception.CheckedException("结束运行回执缺少MDM记录时间，不能补造事件时间");
        if (SecurityUtils.getUser() == null || !Objects.equals(SecurityUtils.getUser().getId(), r.getOperatorId())
                || cn.hutool.core.util.StrUtil.isBlank(r.getEvidenceJson()) || !Objects.equals(closing ? "CLOSE" : "PAUSE", r.getAction())) {
            throw new com.kitex.common.core.exception.CheckedException("设备暂停回执人员或状态证据不匹配");
        }
        var result = new com.kitex.mom.tpm.dto.TpmDevicePauseReceipt();
        result.setId(r.getId().toString());
        result.setRequestId(r.getRequestId());
        result.setTenantId(r.getTenantId());
        result.setFactoryCode(r.getFactoryCode());
        result.setDeviceCode(r.getDeviceCode());
        result.setMoldCode(r.getMoldCode());
        result.setOperatorId(r.getOperatorId());
        result.setEvidenceJson(r.getEvidenceJson());
        result.setAction(r.getAction());
        result.setRecordedTime(r.getCreateTime());
        return result;
    }


    @Override
    @Transactional(rollbackFor = Exception.class)
    public Boolean deviceClose(String deviceCode, String moldCode) {
        var command = new com.kitex.mom.tpm.dto.TpmDevicePauseCommand();
        command.setRequestId(UUID.randomUUID().toString());
        command.setDeviceCode(deviceCode);
        command.setMoldCode(moldCode);
        command.setReason("TPM结束设备业务运行；不解除维修/保养/质量封锁，不代表PLC已停机");
        deviceCloseReceipt(command);
        return Boolean.TRUE;
    }

    /**
     * 生成设备二维码
     *
     * @param printReq 打印Req
     * @return R 对象
     */
    @Override
    public String print(PrintReq printReq) {
        R<MdmDeviceEntity> details = remoteDeviceService.getById(printReq.getIds()[0]);
        if (details.getCode() != 0) {
            throw new RuntimeException("访问设备数据失败，请授权或者检查主数据服务是否运行！");
        }
        MdmDeviceEntity device = details.getData();
        PreviewObj obj = new PreviewObj();
        obj.setTemplateCode(printReq.getTemplateCode());
        String jsonData = JSONUtil.toJsonStr(device);
        obj.setJsonData(jsonData);
        return remotePrintService.preview(obj).getData();
    }

    private MdmDeviceEntity insert(MdmDeviceExcelVO mdmDevice, String factoryCode) {
        MdmDeviceEntity device = new MdmDeviceEntity();
        BeanUtils.copyProperties(mdmDevice, device);
        device.setDeviceState("0");
        device.setFactoryCode(factoryCode);
        return device;
    }


}
