package com.kitex.mom.mes.support;

import com.kitex.common.core.exception.CheckedException;

import java.math.BigDecimal;

/** 将工序通知量交给按整数计数的 QMS 检验批，保留原数量与单位。 */
public final class MesInspectionLotQuantity {

	private MesInspectionLotQuantity() {
	}

	/**
	 * @param quantity 工序原通知量，沿用生产单位
	 * @return QMS 可精确接收的正整数批量
	 * @throws CheckedException 缺量、非正、小数或超出 QMS 整数范围时拒绝建批
	 */
	public static int exact(BigDecimal quantity) {
		if (quantity == null || quantity.signum() <= 0) {
			throw new CheckedException("需检工序的通知量必须为正整数，请核对数量及单位");
		}
		try {
			return quantity.intValueExact();
		} catch (ArithmeticException invalid) {
			throw new CheckedException("需检工序的通知量超出 QMS 正整数计数范围，请核对数量及单位", invalid);
		}
	}
}
