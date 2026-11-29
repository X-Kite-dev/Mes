package com.kitex.mom.tpm.mapper;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.datascope.MomBaseMapper;
import com.kitex.mom.tpm.entity.TpmDeviceItemEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/** 设备点巡检绑定以项目主档的原始 ID 确定组织，设备编码可在不同工厂重复。 */
@Mapper
public interface TpmDeviceItemMapper extends MomBaseMapper<TpmDeviceItemEntity> {

	/** 分页和导出复用有效项目查询。后台计划显式传入计划原有的租户及工厂。 */
	List<TpmDeviceItemEntity> bindings(Page<TpmDeviceItemEntity> page, @Param("tenant") Long tenant,
			@Param("factory") String factory, @Param("query") TpmDeviceItemEntity query, @Param("ids") List<Long> ids);

	/** 执行入口按实际设备或计划的组织和设备取数，空设备不能扩大查询范围。 */
	default List<TpmDeviceItemEntity> forDevice(Long tenant, String factory, String deviceCode, String type) {
		if (tenant == null || tenant <= 0 || StrUtil.isBlank(factory) || StrUtil.isBlank(deviceCode)) {
			throw new CheckedException("点巡检缺少可核实的租户、工厂或设备编码");
		}
		TpmDeviceItemEntity query = new TpmDeviceItemEntity();
		query.setDeviceCode(deviceCode);
		query.setType(type);
		return bindings(null, tenant, factory, query, null);
	}

	/** 在当前事务串行化同厂同设备的台账删除与检项绑定。持锁后再核对 MDM 实物。 */
	int lockDevice(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("deviceCode") String deviceCode);

	/** 只移除指定组织可证明归属的设备项目关联，返回实际删除条数。 */
	int deleteBindings(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("ids") List<Long> ids, @Param("devices") List<String> devices);
}
