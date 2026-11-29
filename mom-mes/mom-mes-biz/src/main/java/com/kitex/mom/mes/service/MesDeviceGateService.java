package com.kitex.mom.mes.service;

import com.kitex.mom.mes.dto.MesDeviceGateDecision;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.enums.MesDeviceGateStageEnum;

/** 派工及设备开机共用的设备运行资格核验。 */
public interface MesDeviceGateService {

    /**
     * 共享正式设备门规则的只读观察，不写设备核验账，不授予开工许可。
     */
    MesDeviceGateDecision previewStart(MesTaskArrangeEntity arrange);

	/** 按原派工核对来源、设备状态和未解除原单，正式提交留存放行或拒绝记录。 */
    MesDeviceGateDecision check(MesDeviceGateStageEnum stage, MesTaskArrangeEntity arrange,
                                String sourceDeviceCode, String worksiteCode);

	/** 按指定工厂和工位核对设备开机资格；开机允许空闲或暂停的合格设备。 */
    MesDeviceGateDecision checkDeviceStart(String deviceCode, String worksiteCode, String factoryCode);
}
