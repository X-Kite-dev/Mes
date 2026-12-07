package com.kitex.mom.iot.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 在网关属性原事务中按真实组织、属性和采集网关登记已结束的设备观察。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface IotEquipmentRuntimeMapper {

	/**
	 * 原件格式或质量不符时保留待核回执。数据库异常继续抛出，原属性与运行观察一并回滚。
	 *
	 * @return RECORDED 或已永久保留的原件待核原因
	 */
	@Select(value = "SELECT mom_iot.record_equipment_runtime_559(#{tenant},#{factory},#{property},#{gateway})",
			affectData = true)
	String record(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("property") Long property, @Param("gateway") Long gateway);
}
