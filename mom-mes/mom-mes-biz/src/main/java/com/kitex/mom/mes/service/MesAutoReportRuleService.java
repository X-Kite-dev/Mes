package com.kitex.mom.mes.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.IService;
import com.kitex.mom.mes.entity.MesAutoReportRuleEntity;

/** 当前实际工厂的设备报工规则维护及原规则回读。 */
public interface MesAutoReportRuleService extends IService<MesAutoReportRuleEntity> {
    IPage<MesAutoReportRuleEntity> queryPage(Page<MesAutoReportRuleEntity> page, MesAutoReportRuleEntity query);

    /** 原规则编码精确查询；当前组织无记录时返回空。 */
    MesAutoReportRuleEntity byCode(String ruleCode);

    MesAutoReportRuleEntity saveRule(MesAutoReportRuleEntity rule);

    MesAutoReportRuleEntity changeStatus(Long id, boolean enabled);

    void deleteRule(Long id);
}
