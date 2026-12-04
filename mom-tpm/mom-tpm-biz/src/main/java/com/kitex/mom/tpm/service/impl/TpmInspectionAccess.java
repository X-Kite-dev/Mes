package com.kitex.mom.tpm.service.impl;

import cn.hutool.core.util.StrUtil;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mdm.dto.MdmFactoryAccessCheck;
import com.kitex.mom.mdm.entity.MdmDeviceEntity;
import com.kitex.mom.mdm.feign.RemoteDeviceService;
import com.kitex.mom.mdm.feign.RemoteMdmFactoryAccessService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 核对点巡检操作人的实际工厂权限，并从 MDM 取该组织的实物设备。 */
@Component
@RequiredArgsConstructor
class TpmInspectionAccess {

	private final RemoteMdmFactoryAccessService factories;
	private final RemoteDeviceService devices;

	/** 同一次操作使用的组织，来自实名上下文和 MDM 的授权回执。 */
	record Scope(Long tenant, String factory) {
	}

	/** 设备执行也可由设备事件发起，组织必须来自本次调用且两个组织过滤均有效。 */
	static Scope currentOrganization() {
		Long tenant = TenantContextHolder.getTenantId();
		String factory = FactoryContextHolder.getFactoryCode();
		if (tenant == null || tenant <= 0 || StrUtil.isBlank(factory) || TenantContextHolder.getTenantSkip()
				|| Boolean.TRUE.equals(FactoryContextHolder.getFactorySkip())) {
			throw new CheckedException("设备业务需要明确当前租户和工厂");
		}
		return new Scope(tenant, factory);
	}

	/** 写操作要求工厂维护权限，现场查看只要求读取权限。 */
	Scope current(boolean write) {
		return current(write, "点巡检");
	}

	/** 设备业务共用的实际工厂鉴权。业务名称用于权限错误提示。 */
	Scope current(boolean write, String operation) {
		var user = SecurityUtils.getUser();
		var authentication = SecurityUtils.getAuthentication();
		Scope scope = currentOrganization();
		if (authentication == null || !authentication.isAuthenticated() || user == null || user.getId() == null
				|| !scope.tenant().equals(user.getTenantId())) {
			throw new CheckedException(operation + "需要实名登录并选择当前租户的实际工厂");
		}
		R<Boolean> result = factories.check(new MdmFactoryAccessCheck().setUserId(user.getId())
				.setFactoryCode(scope.factory()).setRequiredPermission(write ? "write" : "read"));
		if (result == null || !result.isOk() || !Boolean.TRUE.equals(result.getData())) {
			throw new CheckedException("未取得当前工厂所需的" + operation + "访问权限");
		}
		return scope;
	}

	/** 每个申请编码均须对应本厂一条实物主档。缺件、重码或组织不符时整次操作停止。 */
	Map<String, MdmDeviceEntity> requireDevices(Scope scope, List<String> codes) {
		if (codes == null || codes.isEmpty() || codes.stream().anyMatch(StrUtil::isBlank)) {
			throw new CheckedException("请选择实际设备");
		}
		R<List<MdmDeviceEntity>> result = devices.scopedListByCodes(codes);
		if (result == null || !result.isOk() || result.getData() == null) {
			throw new CheckedException("无法读取设备主档，请核对主数据服务");
		}
		Map<String, MdmDeviceEntity> found = new HashMap<>();
		for (MdmDeviceEntity device : result.getData()) {
			if (device == null || !Objects.equals(scope.tenant(), device.getTenantId())
					|| !Objects.equals(scope.factory(), device.getFactoryCode()) || !codes.contains(device.getDeviceCode())
					|| found.putIfAbsent(device.getDeviceCode(), device) != null) {
				throw new CheckedException("设备主档归属或编码不唯一，请核对当前工厂的设备台账");
			}
		}
		if (!found.keySet().containsAll(codes)) {
			throw new CheckedException("所选设备在当前租户和工厂没有有效主档");
		}
		return found;
	}
}
