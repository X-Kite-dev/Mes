package com.kitex.mom.tpm.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.IService;
import com.kitex.mom.tpm.entity.TpmCheckItemEntity;

import java.util.List;

/** 点巡检标准的主档维护。组织和引用校验在服务端完成。 */
public interface TpmCheckItemService extends IService<TpmCheckItemEntity> {

	/** 在当前工厂查找可选项目，支持项目编码、名称和类型。 */
	Page<TpmCheckItemEntity> pageItems(Page<TpmCheckItemEntity> page, TpmCheckItemEntity query);

	/** 按原始 ID 读取当前工厂的有效主档。 */
	TpmCheckItemEntity readItem(Long id);

	/** 导出本厂筛选范围或所选项目。 */
	List<TpmCheckItemEntity> exportItems(TpmCheckItemEntity query, Long[] ids);

	/** 保存本厂标准。改型与设备绑定同步提交，历史点检明细沿用原值。 */
	boolean maintain(TpmCheckItemEntity item, boolean create);

	/** 删除未被设备引用的标准；整批主键须属于本厂。 */
	Boolean removeItemById(List<Long> ids);
}
