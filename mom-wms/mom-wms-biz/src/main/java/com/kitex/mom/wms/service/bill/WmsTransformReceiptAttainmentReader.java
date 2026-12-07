package com.kitex.mom.wms.service.bill;

import com.kitex.mom.wms.dto.WmsWorkOrderReceiptAttainment.TransformReceipt;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 在原工单的仓库查询快照中核实际转换收货，按原收货仓过滤人员可见范围。 */
@Component
@RequiredArgsConstructor
class WmsTransformReceiptAttainmentReader {

	private static final Set<String> CHECKED_STATES = Set.of("ATTRIBUTED", "OTHER_PRODUCT", "UPSTREAM", "OTHER_SOURCE");

	private final NamedParameterJdbcTemplate db;
	private final WmsInBillAccess access;

	/**
	 * 回读原工单涉及的整收、分收及红冲，仓权或原件不全时保留待核。
	 * @param scope 本次实际授权工厂及租户
	 * @param taskId 原 MES 工单主键
	 * @param remaining 本次工单在既有收货原件查询上限中的剩余条数
	 * @return 新合同可用性、范围完整性和已获授权的实际原件
	 */
	Window read(WmsInBillAccess.Scope scope, long taskId, int remaining) {
		var params = new MapSqlParameterSource("tenant", scope.tenant()).addValue("factory", scope.factory())
				.addValue("task", taskId).addValue("limit", remaining + 1);
		Integer deployed = db.queryForObject("""
				SELECT coalesce(max(c.revision),0)
				FROM (VALUES
				    (557,'mom_wms.transform_attainment_557(bigint,text,bigint,integer)'),
				    (556,'mom_wms.transform_attainment_556(bigint,text,bigint,integer)')
				) c(revision,signature)
				JOIN pg_catalog.pg_proc f ON f.oid=pg_catalog.to_regprocedure(c.signature)
				WHERE f.prosecdef AND pg_catalog.has_function_privilege(f.oid,'EXECUTE')
				""", params, Integer.class);
		String query = switch (Objects.requireNonNullElse(deployed, 0)) {
			case 557 -> "SELECT * FROM mom_wms.transform_attainment_557(:tenant,:factory,:task,:limit)";
			case 556 -> "SELECT * FROM mom_wms.transform_attainment_556(:tenant,:factory,:task,:limit)";
			default -> null;
		};
		if (query == null) {
			return new Window(false, false, List.of());
		}
		var receipts = db.query(query, params,
				(row, index) -> new TransformReceipt(row.getString("receipt_id"), row.getString("handover_request"),
						row.getString("warehouse_code"), row.getString("receipt_bill_no"), row.getString("reversal_bill_no"),
						row.getString("material_code"), row.getString("unit"), row.getString("received"), row.getString("reversed"),
						row.getString("source_received"), row.getString("source_reversed"), row.getString("attribution")));
		if (receipts.size() > remaining) {
			return new Window(true, false, List.of());
		}
		var warehouses = receipts.stream().map(TransformReceipt::warehouseCode).filter(Objects::nonNull).distinct().toList();
		var readable = access.readableProductWarehouses(scope, warehouses);
		var visible = new ArrayList<TransformReceipt>();
		boolean complete = true;
		for (var receipt : receipts) {
			if (!readable.contains(receipt.warehouseCode())) {
				complete = false;
				continue;
			}
			complete &= CHECKED_STATES.contains(receipt.attribution());
			visible.add(receipt);
		}
		return new Window(true, complete, List.copyOf(visible));
	}

	/** 同仓授权过滤后的凭证及其对当前原工单的可汇总性。 */
	record Window(boolean available, boolean complete, List<TransformReceipt> receipts) {
	}
}
