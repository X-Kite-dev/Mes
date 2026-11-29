package com.kitex.mom.tpm.service.impl;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.kitex.common.core.entity.BaseCore;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mdm.entity.MdmDeviceClassEntity;
import com.kitex.mom.mdm.entity.MdmDeviceEntity;
import com.kitex.mom.mdm.feign.RemoteDeviceClassService;
import com.kitex.mom.mdm.feign.RemoteDeviceService;
import com.kitex.mom.tpm.entity.TpmCheckPlanEntity;
import com.kitex.mom.tpm.enums.CheckTypeEnum;
import com.kitex.mom.tpm.enums.PlanExecuteStateEnum;
import com.kitex.mom.tpm.mapper.TpmCheckPlanMapper;
import com.kitex.mom.tpm.mapper.TpmDeviceItemMapper;
import com.kitex.mom.tpm.service.TpmCheckPlanService;
import lombok.AllArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.stream.Collectors;

/**
 * 点/巡检计划
 *
 * @author kitex
 * @date 2025-02-18 17:44:03
 */
@Service
@AllArgsConstructor
public class TpmCheckPlanServiceImpl extends ServiceImpl<TpmCheckPlanMapper, TpmCheckPlanEntity> implements TpmCheckPlanService {

    //设备
    private final RemoteDeviceClassService remoteDeviceClassService;
    private final RemoteDeviceService remoteDeviceService;
    private final TpmDeviceItemMapper deviceItems;
    private final TpmInspectionAccess inspectionAccess;

    /**
     * 查询所有设备以及设备结构
     */
    @Override
    public List<MdmDeviceClassEntity> getDevice() {
        List<MdmDeviceClassEntity> data = remoteDeviceClassService.getDeviceClassTreeList().getData();
        if (CollUtil.isEmpty(data)) {
            throw new RuntimeException("获取设备分类信息错误，请维护或授权设备分类权限！");
        }
        return data;
    }

    @Override
    public Page<TpmCheckPlanEntity> pageList(Page toMpPage, TpmCheckPlanEntity tpmCheckPlan) {
        LambdaQueryWrapper<TpmCheckPlanEntity> wrapper = Wrappers.lambdaQuery();
        if (StrUtil.isNotBlank(tpmCheckPlan.getDeviceClass())) {
            //设备分类查询本级以及子级数据
            List<MdmDeviceClassEntity> data = remoteDeviceClassService.getMdmDeviceClassList().getData();
            if (CollUtil.isEmpty(data)) {
                throw new RuntimeException("查询设备分类数据失败，请授权或检查主数据服务是否运行！");
            }
            List<MdmDeviceClassEntity> fatherList = data.stream().filter(item -> tpmCheckPlan.getDeviceClass().equals(item.getCode())).toList();
            List<String> results = getAllCode(new ArrayList<>(), fatherList, data);
            List<MdmDeviceEntity> dataList = remoteDeviceService.getListByClass(results).getData();
            if (CollUtil.isNotEmpty(dataList)) {
                List<String> codeList = dataList.stream().map(MdmDeviceEntity::getDeviceCode).toList();
                wrapper.in(TpmCheckPlanEntity::getDeviceCode, codeList);
            } else {
                return new Page<>();
            }
        }
        wrapper.eq(StrUtil.isNotBlank(tpmCheckPlan.getExecuteState()), TpmCheckPlanEntity::getExecuteState, tpmCheckPlan.getExecuteState());
        wrapper.like(StrUtil.isNotBlank(tpmCheckPlan.getName()), TpmCheckPlanEntity::getName, tpmCheckPlan.getName());
        wrapper.eq(StrUtil.isNotBlank(tpmCheckPlan.getType()), TpmCheckPlanEntity::getType, tpmCheckPlan.getType());
        wrapper.like(StrUtil.isNotBlank(tpmCheckPlan.getDeviceName()), TpmCheckPlanEntity::getDeviceName, tpmCheckPlan.getDeviceName());
        wrapper.like(StrUtil.isNotBlank(tpmCheckPlan.getHandlePersonName()), TpmCheckPlanEntity::getHandlePersonName, tpmCheckPlan.getHandlePersonName());
        wrapper.orderByDesc(BaseCore::getCreateTime);
        return this.page(toMpPage, wrapper);
    }

    @Override
    public Map<String, Long> getCount(TpmCheckPlanEntity tpmCheckPlan) {
        LambdaQueryWrapper<TpmCheckPlanEntity> wrapper = Wrappers.lambdaQuery();
        if (StrUtil.isNotBlank(tpmCheckPlan.getDeviceClass())) {
            //设备分类查询本级以及子级数据
            List<MdmDeviceClassEntity> data = remoteDeviceClassService.getMdmDeviceClassList().getData();
            if (CollUtil.isEmpty(data)) {
                throw new RuntimeException("查询设备分类数据失败，请授权或检查主数据服务是否运行！");
            }
            List<MdmDeviceClassEntity> fatherList = data.stream().filter(item -> tpmCheckPlan.getDeviceClass().equals(item.getCode())).toList();
            List<String> results = getAllCode(new ArrayList<>(), fatherList, data);
            List<MdmDeviceEntity> dataList = remoteDeviceService.getListByClass(results).getData();
            if (CollUtil.isNotEmpty(dataList)) {
                List<String> codeList = dataList.stream().map(MdmDeviceEntity::getDeviceCode).toList();
                wrapper.in(TpmCheckPlanEntity::getDeviceCode, codeList);
            } else {
                return new HashMap<>();
            }
        }
        wrapper.like(StrUtil.isNotBlank(tpmCheckPlan.getName()), TpmCheckPlanEntity::getName, tpmCheckPlan.getName());
        wrapper.eq(StrUtil.isNotBlank(tpmCheckPlan.getType()), TpmCheckPlanEntity::getType, tpmCheckPlan.getType());
        wrapper.like(StrUtil.isNotBlank(tpmCheckPlan.getDeviceName()), TpmCheckPlanEntity::getDeviceName, tpmCheckPlan.getDeviceName());
        wrapper.like(StrUtil.isNotBlank(tpmCheckPlan.getHandlePersonName()), TpmCheckPlanEntity::getHandlePersonName, tpmCheckPlan.getHandlePersonName());
        wrapper.orderByDesc(BaseCore::getCreateTime);
        return this.list(wrapper)
                .stream()
                .collect(Collectors.groupingBy(TpmCheckPlanEntity::getExecuteState, Collectors.counting()));
    }

    private List<String> getAllCode(List<String> results, List<MdmDeviceClassEntity> fatherList, List<MdmDeviceClassEntity> allList) {
        for (MdmDeviceClassEntity father : fatherList) {
            results.add(father.getCode());
            List<MdmDeviceClassEntity> children = allList.stream().filter(item -> father.getCode().equals(item.getParentCode())).toList();
            if (CollUtil.isNotEmpty(children)) {
                getAllCode(results, children, allList);
            }
        }
        return results;
    }


    /**
     * 新增巡检计划
     *
     * @param tpmCheckPlan 计划
     */
    @Override
    public Boolean savePlan(TpmCheckPlanEntity tpmCheckPlan) {
        var scope = inspectionAccess.current(true);
        if (StrUtil.isBlank(tpmCheckPlan.getDeviceCode()) || CheckTypeEnum.getNameByCode(tpmCheckPlan.getType()) == null) {
            throw new CheckedException("请选择实际设备及点检或巡检类型");
        }
        List<String> deviceCodes = Arrays.stream(tpmCheckPlan.getDeviceCode().split(",", -1))
                .map(String::trim).distinct().toList();
        Map<String, MdmDeviceEntity> devices = inspectionAccess.requireDevices(scope, deviceCodes);
        List<TpmCheckPlanEntity> results = new ArrayList<>();
        for (String code : deviceCodes) {
            if (deviceItems.forDevice(scope.tenant(), scope.factory(), code, tpmCheckPlan.getType()).isEmpty()) {
                throw new CheckedException("设备【" + code + "】在当前工厂未绑定对应检项");
            }
            TpmCheckPlanEntity entity = new TpmCheckPlanEntity();
            BeanUtils.copyProperties(tpmCheckPlan, entity, "id", "tenantId", "factoryCode");
            entity.setTenantId(scope.tenant());
            entity.setFactoryCode(scope.factory());
            entity.setExecuteState(PlanExecuteStateEnum.ING.getCode());
            entity.setDeviceCode(code);
            entity.setDeviceName(devices.get(code).getDeviceName());
            results.add(entity);
        }
        return this.saveBatch(results);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updatePlan(TpmCheckPlanEntity change) {
        var scope = inspectionAccess.current(true);
        TpmCheckPlanEntity original = getOne(new LambdaQueryWrapper<TpmCheckPlanEntity>()
                .eq(TpmCheckPlanEntity::getId, change.getId())
                .eq(TpmCheckPlanEntity::getTenantId, scope.tenant())
                .eq(TpmCheckPlanEntity::getFactoryCode, scope.factory()).last("FOR UPDATE"));
        if (original == null) {
            throw new CheckedException("当前工厂没有所选点巡检计划");
        }
        String code = change.getDeviceCode() == null ? original.getDeviceCode() : change.getDeviceCode();
        String type = change.getType() == null ? original.getType() : change.getType();
        if (!Objects.equals(original.getDeviceCode(), code) || !Objects.equals(original.getType(), type)
                || (!PlanExecuteStateEnum.ING.getCode().equals(original.getExecuteState())
                    && PlanExecuteStateEnum.ING.getCode().equals(change.getExecuteState()))) {
            var device = inspectionAccess.requireDevices(scope, Collections.singletonList(code)).get(code);
            if (CheckTypeEnum.getNameByCode(type) == null || deviceItems.forDevice(scope.tenant(), scope.factory(), code, type).isEmpty()) {
                throw new CheckedException("当前工厂设备未维护所选类型的检项");
            }
            change.setDeviceName(device.getDeviceName());
        }
        change.setTenantId(scope.tenant());
        change.setFactoryCode(scope.factory());
        // 上一执行时刻属于调度记录，页面编辑不能覆盖后台已生成任务的进度。
        change.setLastTime(original.getLastTime());
        return updateById(change);
    }
}
