package com.kitex.mom.tpm.dto;

import java.util.List;

/**
 * 供 MES 安灯读取的 TPM 故障分类目录。
 *
 * @param tenantId 已授权租户 ID 文本
 * @param factoryCode 已授权实际工厂编码
 * @param items 当前工厂的有效故障分类，精确查询时最多返回一条
 */
public record TpmAndonFaultDirectory(String tenantId, String factoryCode, List<Item> items) {

	/**
	 * 当前工厂内的一条有效故障分类。
	 *
	 * @param id TPM 故障分类主键文本
	 * @param name 分类当前名称，接受安灯时会保存到原记录
	 */
	public record Item(String id, String name) {
	}
}
