package com.kitex.mom.wms.dto;

import com.kitex.common.core.exception.CheckedException;

import java.math.BigDecimal;

/** WMS 特殊收发基准数量。来源申请与实际收发共用同一精确计量范围。 */
public final class WmsSpecialMovementQuantity {

	private WmsSpecialMovementQuantity() {
	}

	/** 已有库存引擎必须能够在当前字段精度下无损记录该正数。 */
	public static BigDecimal read(String value) {
		if (value == null || !value.matches("(?:0|[1-9][0-9]{0,14})(?:\\.[0-9]{1,6})?")) {
			throw new CheckedException("数量须为普通十进制正数，最多六位小数");
		}
		var number = new BigDecimal(value);
		if (number.signum() <= 0 || !Double.isFinite(number.doubleValue())
				|| BigDecimal.valueOf(number.doubleValue()).compareTo(number) != 0) {
			throw new CheckedException("数量超出现有库存引擎的精确计量范围，请拆分办理");
		}
		return number;
	}
}
