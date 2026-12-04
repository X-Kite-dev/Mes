package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 原替代投料按需求物料单位折算的查看结果。原投料行展示实耗、撤回和未耗，分组余料只展示未耗。
 *
 * @param materialCode 工单中被替代的需求物料编码
 * @param unit 冻结 BOM 中该需求的单位，未知时为空
 * @param ratio 每一需求单位对应的实际替代料数量，取原投料记录
 * @param used 净实耗折合需求量，循环小数以约等号标记
 * @param withdrawn 已入账撤回折合需求量
 * @param remaining 工位未耗折合需求量
 * @param issue 原绑定、单位或数量无法核对的原因，可用时为空
 */
@Schema(description = "替代投料的需求当量")
public record MesFeedDemandBalanceDTO(String materialCode, String unit, String ratio, String used,
		String withdrawn, String remaining, String issue) {
}
