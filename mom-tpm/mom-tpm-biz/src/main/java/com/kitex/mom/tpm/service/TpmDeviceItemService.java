package com.kitex.mom.tpm.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.IService;
import com.kitex.mom.tpm.entity.TpmDeviceItemEntity;

import java.util.List;

/** 设备台账与现场点巡检共用的项目配置。 */
public interface TpmDeviceItemService extends IService<TpmDeviceItemEntity> {

	/** 查看当前工厂所选设备的点检或巡检项目。 */
	Page<TpmDeviceItemEntity> pageList(Page<TpmDeviceItemEntity> page, TpmDeviceItemEntity query);

	/** 导出当前组织符合条件的绑定，可按绑定原 ID 进一步筛选。 */
	List<TpmDeviceItemEntity> exportBindings(TpmDeviceItemEntity query, List<Long> ids);

	/** 现场读取设备或其已关联模具的项目；未配置时阻止发起点检。 */
	List<TpmDeviceItemEntity> getDeviceItemByDeviceCode(String deviceCode, String modeCode, String type);

	/** 为本厂设备追加同组织、同类型的有效项目；原绑定重复选择时复用。 */
	Boolean saveRela(TpmDeviceItemEntity request);

	/** 批量解绑。任一原 ID 不属于当前组织时整批回滚。 */
	boolean unbind(List<Long> ids);
}
