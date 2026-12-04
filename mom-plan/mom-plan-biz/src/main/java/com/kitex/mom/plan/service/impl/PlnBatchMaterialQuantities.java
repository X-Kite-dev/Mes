package com.kitex.mom.plan.service.impl;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mdm.enums.MaterialInboundAllocationMode;
import com.kitex.mom.mdm.feign.RemoteMaterialService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 读取本次正式批次操作所涉物料的当前分摊配置。已接单批次直接核对 MES 原回执。 */
@Component
@RequiredArgsConstructor
class PlnBatchMaterialQuantities {

	private final RemoteMaterialService materials;

	/**
	 * 按编码去重、分组读取启用物料。不同操作重新读取；同次读取只接受当前实际组织中唯一的档案。
	 * @param factory 批次所属工厂
	 * @param productCodes 本次需要复核的来源产品
	 * @return 按产品编码索引的当前分摊方式
	 */
	Map<String, MaterialInboundAllocationMode> load(String factory, Collection<String> productCodes) {
		if (productCodes.isEmpty()) {
			return Map.of();
		}
		Long tenant = TenantContextHolder.getTenantId();
		if (tenant == null || tenant <= 0 || TenantContextHolder.getTenantSkip()
				|| Boolean.TRUE.equals(FactoryContextHolder.getFactorySkip()) || factory == null || factory.isBlank()
				|| !factory.equals(FactoryContextHolder.getFactoryCode())) {
			throw new CheckedException("批次数量核验需要当前租户及实际工厂");
		}
		if (productCodes.stream().anyMatch(code -> code == null || code.isBlank())) {
			throw new CheckedException("批次来源缺少产品编码，无法核验整件或可分割口径");
		}
		List<String> codes = productCodes.stream().distinct().toList();
		Map<String, MaterialInboundAllocationMode> modes = new LinkedHashMap<>();
		for (int start = 0; start < codes.size(); start += 24) {
			var group = codes.subList(start, Math.min(start + 24, codes.size()));
			var reply = materials.getListByCodes(group);
			if (reply == null || !reply.isOk() || reply.getData() == null) {
				throw new CheckedException("未取得批次产品的物料分摊方式，请核对 MDM 后重试");
			}
			for (var row : reply.getData()) {
				if (row == null || !Objects.equals(tenant, row.getTenantId()) || !factory.equals(row.getFactoryCode())
						|| !group.contains(row.getMaterialCode())) {
					throw new CheckedException("物料分摊配置回执与请求的工厂或产品不一致");
				}
				String code = row.getMaterialCode();
				if (!Boolean.TRUE.equals(row.getStatus()) || modes.containsKey(code)) {
					throw new CheckedException("批次物料[" + code + "]已停用或存在重复档案");
				}
				modes.put(code, MaterialInboundAllocationMode.fromCode(row.getInboundAllocationMode()));
			}
			for (String code : group) {
				if (!modes.containsKey(code)) {
					throw new CheckedException("当前工厂缺少批次物料[" + code + "]的分摊配置");
				}
			}
		}
		return modes;
	}
}
