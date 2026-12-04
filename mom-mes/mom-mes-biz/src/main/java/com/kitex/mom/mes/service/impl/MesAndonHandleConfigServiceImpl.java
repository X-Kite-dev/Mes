package com.kitex.mom.mes.service.impl;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.common.seq.api.feign.RemoteSeqConfigService;
import com.kitex.mom.mes.dto.MesAndonHandleConfigVO;
import com.kitex.mom.mes.entity.MesAndonHandleConfigEntity;
import com.kitex.mom.mes.entity.MesAndonHandleConfigStaffEntity;
import com.kitex.mom.mes.enums.AndonHandleConfigLevelEnum;
import com.kitex.mom.mes.mapper.MesAndonHandleConfigMapper;
import com.kitex.mom.mes.service.MesAndonExceptionTypeService;
import com.kitex.mom.mes.service.MesAndonHandleConfigService;
import com.kitex.mom.mes.service.MesAndonHandleConfigStaffService;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 安灯异常处理配置
 *
 * @author kitex
 * @date 2025-02-18 16:20:02
 */
@Service
@AllArgsConstructor
public class MesAndonHandleConfigServiceImpl extends ServiceImpl<MesAndonHandleConfigMapper, MesAndonHandleConfigEntity> implements MesAndonHandleConfigService {

    private final RemoteSeqConfigService seqConfigService;
    private final MesAndonHandleConfigStaffService staffService;
    private final MesAndonExceptionTypeService exceptionTypes;

    /**
     * 保存当前工厂的处理配置，异常类型编码须对应真实配置。
     *
     * @param config 当班处理流程及人员
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void saveData(MesAndonHandleConfigVO config) {
        if (config == null) {
            throw new CheckedException("安灯处理配置不能为空");
        }
        var type = exceptionTypes.lockForHandleConfig(config.getTypeCode());
        long count = this.count(new LambdaQueryWrapper<MesAndonHandleConfigEntity>()
                        .eq(MesAndonHandleConfigEntity::getTenantId, type.getTenantId())
                        .eq(MesAndonHandleConfigEntity::getFactoryCode, type.getFactoryCode())
                        .eq(MesAndonHandleConfigEntity::getTypeCode, config.getTypeCode())
                        .eq(MesAndonHandleConfigEntity::getShiftCode, config.getShiftCode())
//                .and(i -> i.like(MesAndonHandleConfigEntity::getShiftCode, config.getShiftCode()).or().like(MesAndonHandleConfigEntity::getShiftCode, AndonShiftEnum.ALL.getCode()))
        );
        if (count > 0) {
            throw new RuntimeException("安灯异常处理配置设置重复，不可提交");
        }

        MesAndonHandleConfigEntity saveConfig = new MesAndonHandleConfigEntity();
        BeanUtil.copyProperties(config, saveConfig);
        saveConfig.setId(null);
        saveConfig.setTenantId(type.getTenantId());
        saveConfig.setFactoryCode(type.getFactoryCode());
        saveConfig.setTypeName(type.getName());
        var issued = seqConfigService.create("mes_andon_config_code");
        if (issued == null || !issued.isOk() || StrUtil.isBlank(issued.getData())) {
            throw new CheckedException("安灯处理流程编号生成失败");
        }
        saveConfig.setCode(issued.getData());
        if (baseMapper.countStaffOwners(type.getTenantId(), saveConfig.getCode()) != 0) {
            throw new CheckedException("生成的安灯处理流程编号已占用，请核对编号规则");
        }

        // 保存关联人员信息
        List<MesAndonHandleConfigStaffEntity> saveStaffList = new ArrayList<>();
        if (CollUtil.isNotEmpty(config.getGeneralList())) {
            saveStaffList.addAll(config.getGeneralList());
        }
        if (CollUtil.isNotEmpty(config.getSeriousList())) {
            saveStaffList.addAll(config.getSeriousList());
        }

        if (CollUtil.isNotEmpty(saveStaffList)) {
            saveStaffList.forEach(item -> {
                item.setId(null);
                item.setTenantId(type.getTenantId());
                item.setConfigCode(saveConfig.getCode());
            });
            staffService.saveBatch(saveStaffList);
        }

        this.save(saveConfig);
    }

    /**
     * 更新当前工厂的原处理配置，原配置号继续供在途安灯引用。
     *
     * @param config 原配置主键和更新后的处理流程
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateConfig(MesAndonHandleConfigVO config) {
        if (config == null || config.getId() == null) {
            throw new CheckedException("请选择原安灯处理配置");
        }
        var type = exceptionTypes.lockForHandleConfig(config.getTypeCode());
        var original = getOne(new LambdaQueryWrapper<MesAndonHandleConfigEntity>()
                .eq(MesAndonHandleConfigEntity::getTenantId, type.getTenantId())
                .eq(MesAndonHandleConfigEntity::getFactoryCode, type.getFactoryCode())
                .eq(MesAndonHandleConfigEntity::getId, config.getId())
                .last("FOR UPDATE"));
        if (original == null) {
            throw new CheckedException("当前工厂未找到原安灯处理配置");
        }
        if (baseMapper.countStaffOwners(type.getTenantId(), original.getCode()) != 1) {
            throw new CheckedException("原流程编码在租户内不唯一，请先核对处理配置与人员归属");
        }
        long count = this.count(new LambdaQueryWrapper<MesAndonHandleConfigEntity>()
                        .eq(MesAndonHandleConfigEntity::getTenantId, type.getTenantId())
                        .eq(MesAndonHandleConfigEntity::getFactoryCode, type.getFactoryCode())
                        .eq(MesAndonHandleConfigEntity::getTypeCode, config.getTypeCode())
                        .eq(MesAndonHandleConfigEntity::getShiftCode, config.getShiftCode())
                        .ne(MesAndonHandleConfigEntity::getId, config.getId())
//                .and(i -> i.like(MesAndonHandleConfigEntity::getShiftCode, config.getShiftCode()).or().like(MesAndonHandleConfigEntity::getShiftCode, AndonShiftEnum.ALL.getCode()))
        );
        if (count > 0) {
            throw new RuntimeException("安灯异常处理配置设置重复，不可提交");
        }

        MesAndonHandleConfigEntity saveConfig = new MesAndonHandleConfigEntity();
        BeanUtil.copyProperties(config, saveConfig);
        saveConfig.setTenantId(type.getTenantId());
        saveConfig.setFactoryCode(type.getFactoryCode());
        saveConfig.setTypeName(type.getName());
        saveConfig.setCode(original.getCode());

        staffService.remove(new LambdaUpdateWrapper<MesAndonHandleConfigStaffEntity>()
                .eq(MesAndonHandleConfigStaffEntity::getTenantId, type.getTenantId())
                .eq(MesAndonHandleConfigStaffEntity::getConfigCode, original.getCode()));

        // 保存关联人员信息
        List<MesAndonHandleConfigStaffEntity> saveStaffList = new ArrayList<>();
        if (CollUtil.isNotEmpty(config.getGeneralList())) {
            saveStaffList.addAll(config.getGeneralList());
        }
        if (CollUtil.isNotEmpty(config.getSeriousList())) {
            saveStaffList.addAll(config.getSeriousList());
        }

        if (CollUtil.isNotEmpty(saveStaffList)) {
            saveStaffList.forEach(item -> {
                item.setId(null);
                item.setTenantId(type.getTenantId());
                item.setConfigCode(saveConfig.getCode());
            });
            staffService.saveBatch(saveStaffList);
        }

        this.updateById(saveConfig);
    }

    /**
     * 查询详情
     *
     * @param id
     * @return
     */
    @Override
    public MesAndonHandleConfigVO getConfig(Long id) {
        MesAndonHandleConfigVO result = new MesAndonHandleConfigVO();
        MesAndonHandleConfigEntity config = this.getById(id);
        BeanUtil.copyProperties(config, result);
        // 关联表
        List<MesAndonHandleConfigStaffEntity> allList = staffService.list(new LambdaUpdateWrapper<MesAndonHandleConfigStaffEntity>()
                .eq(MesAndonHandleConfigStaffEntity::getConfigCode, config.getCode()));
        result.setGeneralList(allList.stream().filter(item -> AndonHandleConfigLevelEnum.GENERAL.getCode().equals(item.getLevel())).collect(Collectors.toList()));
        result.setSeriousList(allList.stream().filter(item -> AndonHandleConfigLevelEnum.SERIOUS.getCode().equals(item.getLevel())).collect(Collectors.toList()));
        return result;
    }

}
