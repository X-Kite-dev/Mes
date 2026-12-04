package com.kitex.mom.mdm.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 设备报工规则可引用的已启用主数据。配置按编码引用，重码须在保存时拒绝。
 *
 * @param code 设备、工序或工位的实际业务编码
 * @param name 主档名称
 * @param factoryCode 该主档所属的实际工厂
 */
@Schema(description = "设备报工规则主数据候选")
public record MdmReportRuleOption(String code, String name, String factoryCode) {
}
