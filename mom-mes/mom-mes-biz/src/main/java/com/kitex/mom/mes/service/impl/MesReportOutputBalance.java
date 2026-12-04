package com.kitex.mom.mes.service.impl;

import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.enums.QualityQuantityStatusEnum;

import java.math.BigDecimal;

/**
 * 从有效报工原件核算生产与质量数量。工序质量同步和末序入库使用同一口径。
 *
 * @param effective 纠正后的实际产出，以原报工单位计
 * @param released 可用产出，含免检
 * @param pending 尚待判定的产出
 * @param rejected 已判退产出
 */
record MesReportOutputBalance(BigDecimal effective, BigDecimal released, BigDecimal pending, BigDecimal rejected) {

	private static final BigDecimal ZERO = BigDecimal.ZERO;
	static final MesReportOutputBalance EMPTY = new MesReportOutputBalance(ZERO, ZERO, ZERO, ZERO);

	/** 退回重过站没有新产出。历史账无法核平时，仅保留可确认的数量，其余返回空值。 */
	static MesReportOutputBalance read(MesTaskReportEntity report) {
		String kind = report.getExecutionKind();
		if (MesIdentifierRouteReturnCoordinator.ROUTE_RETURN.equals(kind)) {
			return EMPTY;
		}
		if (kind != null && !kind.isBlank() && !MesIdentifierRouteReturnCoordinator.NORMAL.equals(kind)) {
			return unknown(null);
		}
		BigDecimal original = report.getReportNum();
		BigDecimal effective = report.getEffectiveReportNum();
		BigDecimal corrected = report.getCorrectedReportNum();
		if (effective == null && (corrected == null || corrected.signum() == 0)) {
			effective = original;
		}
		if (!nonnegative(original) || !nonnegative(effective) || effective.compareTo(original) > 0
				|| original.subtract(effective).compareTo(corrected == null ? ZERO : corrected) != 0) {
			return unknown(null);
		}
		String state = report.getQualityQuantityStatus();
		BigDecimal good = report.getQualityReleasedNum();
		BigDecimal waiting = report.getQualityPendingNum();
		BigDecimal bad = report.getQualityRejectedNum();
		if (QualityQuantityStatusEnum.NOT_REQUIRED.name().equals(state)) {
			// 旧免检报工未记有效量和纠正量时，可留空或以零初始化放行量。
			boolean legacyZero = report.getEffectiveReportNum() == null && (corrected == null || corrected.signum() == 0)
					&& good != null && good.signum() == 0;
			if ((waiting == null || waiting.signum() == 0) && (bad == null || bad.signum() == 0)
					&& (good == null || legacyZero || good.compareTo(original) == 0 || good.compareTo(effective) == 0)) {
				return new MesReportOutputBalance(effective, effective, ZERO, ZERO);
			}
			return unknown(effective);
		}
		if (state == null || !nonnegative(good) || !nonnegative(waiting) || !nonnegative(bad)
				|| effective.compareTo(good.add(waiting).add(bad)) != 0) {
			return unknown(effective);
		}
		boolean consistent = switch (state) {
			case "PENDING" -> waiting.compareTo(effective) == 0;
			case "RELEASED" -> good.compareTo(effective) == 0;
			case "REJECTED" -> bad.compareTo(effective) == 0;
			case "PARTIAL" -> good.signum() + waiting.signum() + bad.signum() >= 2;
			default -> false;
		};
		return consistent ? new MesReportOutputBalance(effective, good, waiting, bad) : unknown(effective);
	}

	private static boolean nonnegative(BigDecimal quantity) {
		return quantity != null && quantity.signum() >= 0;
	}

	private static MesReportOutputBalance unknown(BigDecimal effective) {
		return new MesReportOutputBalance(effective, null, null, null);
	}

	/** 初封和重组均核对整笔有效产出，待判、判退或数量不平时不得作为已放行容器装箱。 */
	boolean fullyReleased() {
		return effective != null && effective.signum() > 0
				&& released != null && released.compareTo(effective) == 0
				&& pending != null && pending.signum() == 0
				&& rejected != null && rejected.signum() == 0;
	}

	/** 任一来源未核清的分量在合计中仍为未知，其他分量可继续核对。 */
	MesReportOutputBalance plus(MesReportOutputBalance next) {
		return new MesReportOutputBalance(add(effective, next.effective), add(released, next.released),
				add(pending, next.pending), add(rejected, next.rejected));
	}

	private static BigDecimal add(BigDecimal left, BigDecimal right) {
		return left == null || right == null ? null : left.add(right);
	}
}
