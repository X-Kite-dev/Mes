package com.kitex.mom.tpm.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.kitex.mom.tpm.dto.TpmAndonFaultDirectory;
import com.kitex.mom.tpm.entity.TpmRepairFaultClassEntity;

import java.util.ArrayList;

/** 设备故障分类维护及安灯目录查询。 */
public interface TpmRepairFaultClassService extends IService<TpmRepairFaultClassEntity> {

    Boolean removeClassById(ArrayList<Long> toList);

    /**
     * 按实际授权工厂查询有效分类。
     *
     * @param faultId 指定分类主键，为空时列出目录
     * @return 当前组织及其可选分类
     */
    TpmAndonFaultDirectory andonDirectory(Long faultId);
}
