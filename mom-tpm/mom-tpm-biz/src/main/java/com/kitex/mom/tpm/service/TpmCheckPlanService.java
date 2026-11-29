package com.kitex.mom.tpm.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.IService;
import com.kitex.mom.mdm.entity.MdmDeviceClassEntity;
import com.kitex.mom.tpm.entity.TpmCheckPlanEntity;

import java.util.List;
import java.util.Map;

/** 按设备及所属工厂维护点巡检计划。 */
public interface TpmCheckPlanService extends IService<TpmCheckPlanEntity> {

    List<MdmDeviceClassEntity> getDevice();

    Page<TpmCheckPlanEntity> pageList(Page toMpPage, TpmCheckPlanEntity tpmCheckPlan);

    Map<String, Long> getCount(TpmCheckPlanEntity tpmCheckPlan);


    /** 批量为本厂不同设备创建计划，每台均须有对应类型的检项。 */
    Boolean savePlan(TpmCheckPlanEntity tpmCheckPlan);

    /** 沿原组织调整计划，变更设备或类型时重新核对项目。 */
    boolean updatePlan(TpmCheckPlanEntity change);
}
