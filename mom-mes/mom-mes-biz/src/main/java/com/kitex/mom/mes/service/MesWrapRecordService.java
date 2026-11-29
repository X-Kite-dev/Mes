package com.kitex.mom.mes.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.kitex.mom.mes.entity.MesWrapRecordEntity;

import java.util.List;

/**
 * 包装装箱扫码记录
 *
 * @author kitex
 * @since 2025-04-01
 */
public interface MesWrapRecordService extends IService<MesWrapRecordEntity> {

    /**
     * 为来源行和目标箱已有成员核对原报工模式、产出及质量余额。部分放行后无法按装箱行定位已放行实物。
     *
     * @param records 候选页或持有工单锁的命令读取的内容行，带回模式、原报工余额与质量限制
     * @param factory 已授权的实际工厂
     */
    void loadRepackModes(List<MesWrapRecordEntity> records, String factory);

    /**
     * 删除
     *
     * @param id
     */
    void removeData(Long id);

    /** 按本页装箱成员读取当前组织下的原报工与质量余额，历史断链保留空值。 */
    void loadBoxReportSources(List<MesWrapRecordEntity> records, String factory);
}
