package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.dto.MdmBomChildListDTO;
import com.kitex.mom.mes.dto.MesFeedDemandBalanceDTO;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.mapper.MesTaskMapper;
import com.kitex.mom.mes.util.MesFrozenBomProjection;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 从当前页所涉工单的冻结 BOM 读取需求单位，以投料时实记比例解释数量。 */
final class MesFeedDemandBalances {

	private final Map<String, Map<String, String>> units = new HashMap<>();

	/** 只查已授权结果中有替代关系的工单。同号工单或同码组件单位冲突时保留待核。 */
	MesFeedDemandBalances(MesTaskMapper tasks, Long tenant, String factory, Collection<String> orderCodes) {
		var codes = new ArrayList<>(orderCodes);
		for (int start = 0; start < codes.size(); start += 100) {
			var batch = codes.subList(start, Math.min(start + 100, codes.size()));
			var orders = tasks.selectList(new LambdaQueryWrapper<MesTaskEntity>()
					.select(MesTaskEntity::getCode, MesTaskEntity::getBomSnapshot)
					.eq(MesTaskEntity::getTenantId, tenant)
					.eq(MesTaskEntity::getFactoryCode, factory)
					.in(MesTaskEntity::getCode, batch));
			for (var order : orders) {
				if (units.containsKey(order.getCode())) {
					units.put(order.getCode(), Map.of());
					continue;
				}
				Map<String, String> frozen = new HashMap<>();
				try {
					collectUnits(MesFrozenBomProjection.readSnapshot(order.getBomSnapshot()), frozen);
				} catch (CheckedException invalidSnapshot) {
					// 单张历史工单的快照不完整，保留本页其他工单和原投料数量。
					frozen.clear();
				}
				units.put(order.getCode(), frozen);
			}
		}
	}

	private static void collectUnits(List<MdmBomChildListDTO> nodes, Map<String, String> target) {
		for (var node : nodes) {
			target.merge(node.getMaterialCode(), Objects.toString(node.getUnit(), ""),
					(first, next) -> first.equals(next) ? first : "");
			if (node.getChildren() != null) {
				collectUnits(node.getChildren(), target);
			}
		}
	}

	/** 标记缺失但原行明确用了不同物料时仍显示待核，普通主料行沿原单位展示。 */
	static boolean relevant(String requirement, String actual, Boolean substitute) {
		return Boolean.TRUE.equals(substitute)
				|| (requirement != null && !requirement.isBlank() && !requirement.equals(actual));
	}

	/** remaining 由原投料或同单位、同绑定的分组核算，历史矛盾时不给出派生当量。 */
	MesFeedDemandBalanceDTO read(String order, String requirement, String actual, Boolean substitute,
			BigDecimal ratio, String actualUnit, BigDecimal used, BigDecimal withdrawn, BigDecimal remaining) {
		if (!relevant(requirement, actual, substitute)) {
			return null;
		}
		String unit = units.getOrDefault(order, Map.of()).get(requirement == null ? "" : requirement);
		String factor = ratio != null && ratio.signum() > 0 ? ratio.stripTrailingZeros().toPlainString() : null;
		String issue = null;
		if (!Boolean.TRUE.equals(substitute) || actual == null || actual.isBlank() || actual.equals(requirement)
				|| requirement == null || requirement.isBlank() || factor == null) {
			issue = "原投料的替代绑定或比例待核";
		} else if (unit == null || unit.isBlank() || actualUnit == null || actualUnit.isBlank()) {
			issue = "冻结需求单位或原投料单位待核";
		} else if (remaining == null || remaining.signum() < 0) {
			issue = "原投料余额待核";
		}
		if (issue != null) {
			return new MesFeedDemandBalanceDTO(requirement, unit, factor, null, null, null, issue);
		}
		return new MesFeedDemandBalanceDTO(requirement, unit, factor, equivalent(used, ratio),
				equivalent(withdrawn, ratio), equivalent(remaining, ratio), null);
	}

	/** 循环小数按冻结 BOM 页面已有的六位舍入口径提示约数，永不回写执行数量。 */
	static String equivalent(BigDecimal quantity, BigDecimal ratio) {
		if (quantity == null) {
			return null;
		}
		try {
			return quantity.divide(ratio).stripTrailingZeros().toPlainString();
		} catch (ArithmeticException repeating) {
			return "≈" + quantity.divide(ratio, 6, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
		}
	}
}
