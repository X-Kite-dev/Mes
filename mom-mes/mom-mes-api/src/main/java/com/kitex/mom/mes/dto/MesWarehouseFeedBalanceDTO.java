package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.util.Map;

/**
 * 投料原行的当前未耗量，以及各笔原出库流水仍可能对应的实物量。
 *
 * @param remaining 本次读取时的投料量减净实耗量，使用原单位的十进制文本；数量或单位待核时为空
 * @param unit 投料基本单位
 * @param byOutflow 以原出库流水主键文本定位的范围；缺少可核来源或数量时为空集合
 */
@Schema(description = "投料与逐来源未耗量")
public record MesWarehouseFeedBalanceDTO(
		@Schema(description = "当前未耗总量，待核时为空") String remaining,
		@Schema(description = "投料基本单位") String unit,
		@Schema(description = "按原出库流水主键查询未耗范围") Map<String, Range> byOutflow) {

	public MesWarehouseFeedBalanceDTO {
		byOutflow = Map.copyOf(byOutflow);
	}

	/**
	 * 各界限均按本次投料原单位表示。两者相同时可以确定该来源的未耗量。
	 * @param minimum 此来源至少还有的数量
	 * @param maximum 此来源至多还有的数量
	 */
	public record Range(
			@Schema(description = "未耗下限") String minimum,
			@Schema(description = "未耗上限") String maximum) {
		/** 来源净投入扣除整笔实耗得到保底量；上限同时受来源净投入和整笔未耗量约束。 */
		public static Range forSource(BigDecimal sourceNet, BigDecimal totalUsed, BigDecimal totalRemaining) {
			BigDecimal minimum = sourceNet.subtract(totalUsed).max(BigDecimal.ZERO);
			BigDecimal maximum = sourceNet.min(totalRemaining);
			return new Range(minimum.stripTrailingZeros().toPlainString(), maximum.stripTrailingZeros().toPlainString());
		}
	}
}
