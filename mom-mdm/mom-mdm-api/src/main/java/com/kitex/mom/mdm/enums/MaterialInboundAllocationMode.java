package com.kitex.mom.mdm.enums;

import com.kitex.common.core.exception.CheckedException;

import java.math.BigDecimal;

/** 产品的整件或可分割计量口径。APS 合批入库还按该口径将数量归属到冻结的来源计划。 */
public enum MaterialInboundAllocationMode {

	/** 可分割物料沿用累计比例与八位小数尾差分配。 */
	PROPORTIONAL("可分割，按比例"),

	/** 整件物料按冻结的来源顺序填满各计划的剩余额度。 */
	WHOLE_IN_ORDER("整件，按来源顺序");

	private final String label;

	MaterialInboundAllocationMode(String label) {
		this.label = label;
	}

	/** 维护界面、入库预览及导出共用的业务名称。 */
	public String getLabel() {
		return label;
	}

	/** 读取明确的配置编码。新接单缺少主数据口径时应先核对 MDM 部署。 */
	public static MaterialInboundAllocationMode fromCode(String code) {
		for (var mode : values()) {
			if (mode.name().equals(code)) {
				return mode;
			}
		}
		throw new CheckedException("成品入库分摊方式缺失或无效，请核对物料档案");
	}

	/** 旧 Excel 模板没有分摊列，延用比例口径；新模板同时接受中文名称和配置编码。 */
	public static MaterialInboundAllocationMode fromExcel(String value) {
		if (value == null || value.isBlank()) {
			return PROPORTIONAL;
		}
		for (var mode : values()) {
			if (mode.label.equals(value.trim())) {
				return mode;
			}
		}
		return fromCode(value.trim());
	}

	/**
	 * APS 调整、锁定、正式下达与 MES 首次接单共用的来源检查。
	 * 原计划量与本批分配量均以产品基本单位计；错误应能定位到计划员可修改的行。
	 */
	public void checkPlanSource(String batch, String product, String issue, BigDecimal demand, BigDecimal share) {
		checkPlanQuantity(batch, product, issue, "原计划量", demand);
		checkPlanQuantity(batch, product, issue, "本批分配量", share);
	}

	private void checkPlanQuantity(String batch, String product, String issue, String field, BigDecimal value) {
		String source = String.format("批次[%s] 来源计划[%s] 物料[%s] %s", batch, issue, product, field);
		if (value == null || value.signum() <= 0) {
			throw new CheckedException(source + "必须大于 0");
		}
		BigDecimal exact = value.stripTrailingZeros();
		if (this == WHOLE_IN_ORDER && exact.scale() > 0) {
			throw new CheckedException(source + "为 " + exact.toPlainString() + "，整件物料须按整数分配");
		}
		if (exact.scale() > 8 || exact.precision() - exact.scale() > 12) {
			throw new CheckedException(source + "超出批次数量范围，最多 12 位整数和 8 位小数");
		}
	}

	/** 整件以物料基本单位计量，接受 1.00 等数值等于整数的表示。 */
	public void checkQuantity(BigDecimal quantity) {
		if (this == WHOLE_IN_ORDER && (quantity == null || quantity.stripTrailingZeros().scale() > 0)) {
			throw new CheckedException("整件物料的来源分配、成品入库和红冲数量必须为整数");
		}
	}

	/** 校验新工单的生产数量，单位为产品基本单位。整件接受 1.00，拒绝 1.5。 */
	public void checkWorkOrderQuantity(BigDecimal quantity) {
		if (quantity == null || quantity.signum() <= 0) {
			throw new CheckedException("工单生产数量必须大于零");
		}
		if (this == WHOLE_IN_ORDER && quantity.stripTrailingZeros().scale() > 0) {
			throw new CheckedException("整件物料的工单生产数量须为整数");
		}
	}
}
