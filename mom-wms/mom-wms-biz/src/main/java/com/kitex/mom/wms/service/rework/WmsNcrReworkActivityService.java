package com.kitex.mom.wms.service.rework;

import static com.kitex.mom.wms.service.rework.WmsNcrReworkRules.require;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mdm.entity.MdmWarehouseEntity;
import com.kitex.mom.mdm.feign.RemoteWarehouseService;
import com.kitex.mom.wms.dto.WmsNcrReworkActivityDTO.Action;
import com.kitex.mom.wms.dto.WmsNcrReworkActivityDTO.Criteria;
import com.kitex.mom.wms.dto.WmsNcrReworkActivityDTO.Report;
import com.kitex.mom.wms.dto.WmsNcrReworkActivityDTO.Total;
import com.kitex.mom.wms.dto.WmsNcrReworkActivityDTO.Warehouse;
import com.kitex.mom.wms.service.WmsMobileWarehouseAccess;
import com.kitex.mom.wms.service.bill.WmsBillPermissionProofs;
import com.kitex.mom.wms.service.bill.WmsBillPermissionProofs.Check;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.temporal.ChronoUnit;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/** 核对已授权原仓的返工作业与库存结果。汇总和明细共用本次查询的永久事实。 */
@Service
@RequiredArgsConstructor
public class WmsNcrReworkActivityService {

	private static final String READ_PERMISSION = "wmsQualityStatus:show";
	private static final int MAX_ACTIVITY = 5000;
	private static final Set<Integer> PAGE_SIZES = Set.of(20, 50, 100);

	private final WmsMobileWarehouseAccess factories;
	private final WmsBillPermissionProofs permissions;
	private final RemoteWarehouseService warehouses;
	private final WmsNcrReworkRepository repository;

	/** 当前工厂有质量读取权限的实际仓库，含保留读取权限的停用原仓。 */
	public List<Warehouse> readableWarehouses() {
		factories.requireFactory(false);
		var tenant = TenantContextHolder.getTenantId();
		var factory = FactoryContextHolder.getFactoryCode();
		R<List<MdmWarehouseEntity>> response;
		try {
			response = warehouses.getMenuConfigurationWarehouses();
		} catch (RuntimeException unavailable) {
			throw new CheckedException("暂时无法核对当前工厂仓库", unavailable);
		}
		require(response != null && response.isOk() && response.getData() != null, "暂时无法核对当前工厂仓库");
		Set<String> seen = new HashSet<>();
		var catalog = response.getData().stream().map(row -> {
			require(row != null && Objects.equals(tenant, row.getTenantId()) && Objects.equals(factory, row.getFactoryCode())
					&& validCode(row.getWarehouseCode()) && row.getStatus() != null && seen.add(row.getWarehouseCode()),
					"仓库目录含重复编码或组织范围不一致");
			return new Warehouse(row.getWarehouseCode(), row.getWarehouseName(), row.getStatus());
		}).toList();
		permissions.prefetch(catalog.stream().map(row -> check(row.code())).toList());
		return catalog.stream().filter(row -> canRead(row.code())).toList();
	}

	/**
	 * 在实际工厂和原仓取证。起止日均含，最多 31 天。
	 *
	 * @param input 原仓及可选原物料、隔离单号
	 * @param page 从 1 起算的页码
	 * @param size 每页条数
	 * @return 按原单位汇总的作业量及库存结果、本次快照对应的分页原件
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Report report(Criteria input, int page, int size) {
		require(input.from() != null && input.to() != null && input.from().getYear() >= 1 && input.to().getYear() <= 9998
				&& !input.to().isBefore(input.from()) && ChronoUnit.DAYS.between(input.from(), input.to()) < 31,
				"请选择完整的发生日期，最多查询连续 31 天");
		require(page > 0 && PAGE_SIZES.contains(size), "分页支持每页 20、50 或 100 笔");
		require(validCode(input.warehouseCode()), "请选择实际原仓");
		Criteria scope = new Criteria(input.warehouseCode(), input.from(), input.to(),
				optionalCode(input.materialCode()), optionalCode(input.holdNo()));
		factories.requireFactory(false);
		permissions.prefetch(List.of(check(scope.warehouseCode())));
		require(canRead(scope.warehouseCode()), "当前账号没有该原仓的质量读取权限");
		var tenant = TenantContextHolder.getTenantId();
		var factory = FactoryContextHolder.getFactoryCode();

		try {
			var rows = repository.activity(tenant, factory, scope);
			require(rows.size() <= MAX_ACTIVITY, "期间动作超过 5000 笔，请缩短日期或按物料、隔离单查询");
			Map<String, Map<Action, BigDecimal>> sums = new TreeMap<>();
			int unverified = 0;
			int awaitingQms = 0;
			for (var row : rows) {
				if (row.issue() != null) {
					unverified++;
					continue;
				}
				if (row.awaitingQms()) {
					awaitingQms++;
				}
				sums.computeIfAbsent(row.unit(), ignored -> new EnumMap<>(Action.class))
						.merge(row.action(), new BigDecimal(row.quantity()), BigDecimal::add);
			}
			int offset = (int) Math.min((long) (page - 1) * size, rows.size());
			var totals = sums.entrySet().stream().map(row -> total(row.getKey(), row.getValue())).toList();
			return new Report(tenant.toString(), factory, scope, page, size, rows.size(), unverified, awaitingQms,
					totals, List.copyOf(rows.subList(offset, Math.min(offset + size, rows.size()))));
		} catch (DataAccessException unavailable) {
			throw new CheckedException("暂时无法读取仓储返工原件，请核对数据库升级和读取授权", unavailable);
		}
	}

	/** 作废只冲减完成登记，复核退回单独统计原库存的实际去向。 */
	private Total total(String unit, Map<Action, BigDecimal> values) {
		BigDecimal completed = values.getOrDefault(Action.COMPLETE, BigDecimal.ZERO);
		BigDecimal voided = values.getOrDefault(Action.VOID, BigDecimal.ZERO);
		return new Total(unit, decimal(completed), decimal(voided), decimal(completed.subtract(voided)),
				decimal(values.getOrDefault(Action.RELEASE, BigDecimal.ZERO)),
				decimal(values.getOrDefault(Action.RETURN, BigDecimal.ZERO)));
	}

	private String decimal(BigDecimal value) {
		return value.stripTrailingZeros().toPlainString();
	}

	private String optionalCode(String value) {
		if (value == null || value.isBlank()) {
			return null;
		}
		String code = value.strip();
		require(validCode(code), "物料编码或隔离单号格式不合法");
		return code;
	}

	private boolean validCode(String value) {
		return value != null && !value.isBlank() && value.equals(value.strip()) && value.length() <= 100
				&& !value.contains("*") && !value.contains("?") && value.chars().noneMatch(Character::isISOControl);
	}

	private Check check(String warehouse) {
		return new Check("quality", "show", warehouse, READ_PERMISSION);
	}

	private boolean canRead(String warehouse) {
		return permissions.hasProof("quality", "show", warehouse, READ_PERMISSION);
	}
}
