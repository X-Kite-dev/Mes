package com.kitex.mom.tpm.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import java.util.List;
import com.kitex.mom.tpm.entity.TpmEventRecordEntity;

/** 设备履历登记及当前工厂的原件查询。 */
public interface TpmEventRecordService extends IService<TpmEventRecordEntity> {

    /** 读取本厂指定设备的履历，点检来源的开机记录须能核到本租户原任务。 */
    List<TpmEventRecordEntity> forDevice(String deviceCode);

    /** 分页按设备编码、名称和事件类型查询，组织规则与设备台账一致。 */
    Page<TpmEventRecordEntity> history(Page<TpmEventRecordEntity> page, TpmEventRecordEntity filters);
}
