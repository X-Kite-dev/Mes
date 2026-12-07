package com.kitex.mom.wms.service.bill;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.mom.wms.dto.WmsWorkOrderReceiptAttainment.OutsourceReceipt;
import com.kitex.mom.wms.dto.WmsWorkOrderReceiptAttainment.OutsourceShare;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** 在工单对账快照内读取委外末序实际过账及冻结份额，并按原仓扣除不可查看的凭证。 */
@Component
@RequiredArgsConstructor
class WmsOutsourceReceiptAttainmentReader {

	private static final String CATALOG = """
			SELECT CASE
			         WHEN h.oid IS NULL AND p.oid IS NULL THEN 'ABSENT'
			         WHEN h.relkind IN ('r','p') AND p.oid IS NOT NULL AND p.prosecdef
			          AND pg_catalog.has_schema_privilege(h.relnamespace, 'USAGE')
			          AND pg_catalog.has_function_privilege(p.oid, 'EXECUTE') THEN 'READY'
			         WHEN h.relkind IN ('r','p') AND NOT h.relrowsecurity
			          AND pg_catalog.has_schema_privilege(h.relnamespace, 'USAGE')
			          AND pg_catalog.has_table_privilege(h.oid, 'SELECT') THEN 'LEGACY'
			         ELSE 'RESTRICTED'
			       END
			FROM (VALUES (1)) AS seed(value)
			LEFT JOIN pg_catalog.pg_namespace s ON s.nspname='mom_wms'
			LEFT JOIN pg_catalog.pg_class h
			       ON h.relnamespace=s.oid AND h.relname='wms_outsource_terminal_handover_524'
			LEFT JOIN pg_catalog.pg_proc p
			       ON p.oid=pg_catalog.to_regprocedure('mom_wms.outsource_attainment_553(bigint,text,bigint,integer)')
			""";

	private final NamedParameterJdbcTemplate db;
	private final WmsInBillAccess access;
	private final ObjectMapper json;

	/**
	 * 复用外层可重复读快照。缺原件、超过剩余上限或库位对应仓不可读时，工单汇总保持待核。
	 * @param scope 实际租户和工厂
	 * @param taskId 原 MES 工单主键
	 * @param remaining 除普通通知外允许纳入的交仓原件数
	 * @return 完整性及可向当前岗位展示的仓库实收原件
	 */
	Window read(WmsInBillAccess.Scope scope, long taskId, int remaining) {
		var params = new MapSqlParameterSource("tenant", scope.tenant()).addValue("factory", scope.factory())
				.addValue("task", taskId).addValue("limit", remaining + 1);
		String state = db.queryForObject(CATALOG, params, String.class);
		return switch (Objects.requireNonNull(state)) {
			case "ABSENT" -> new Window(true, List.of());
			case "READY" -> readPosted(scope, params, remaining);
			case "LEGACY" -> new Window(!Boolean.TRUE.equals(db.queryForObject("""
					SELECT EXISTS (
					    SELECT 1 FROM mom_wms.wms_outsource_terminal_handover_524 h
					    WHERE (h.tenant_id,h.factory_code,h.task_id)=(:tenant,:factory,:task)
					      AND (h.receipt_flow_id IS NOT NULL OR h.reversal_flow_id IS NOT NULL
					           OR h.status IN ('RECEIVED','REVERSE_PENDING','REVERSED'))
					)
					""", params, Boolean.class)), List.of());
			default -> new Window(false, List.of());
		};
	}

	/** 正向和整份红冲的仓一致，继续沿用原工单成品对账的仓级查看权。 */
	private Window readPosted(WmsInBillAccess.Scope scope, MapSqlParameterSource params, int remaining) {
		var rows = db.query("SELECT * FROM mom_wms.outsource_attainment_553(:tenant,:factory,:task,:limit)",
				params, (row, index) -> original(row));
		if (rows.size() > remaining) {
			return new Window(false, List.of());
		}
		var warehouses = rows.stream().map(row -> row.receipt().warehouseCode()).filter(Objects::nonNull).distinct().toList();
		var readable = access.readableProductWarehouses(scope, warehouses);
		var visible = new ArrayList<OutsourceReceipt>();
		boolean complete = true;
		for (var row : rows) {
			if (!row.posted() || !readable.contains(row.receipt().warehouseCode())) {
				complete = false;
				continue;
			}
			complete &= row.validShares();
			visible.add(row.receipt());
		}
		return new Window(complete, List.copyOf(visible));
	}

	private Observed original(ResultSet row) throws SQLException {
		String material = row.getString("material_code");
		String originalShares = row.getString("shares");
		var shares = readShares(originalShares, material);
		var receipt = new OutsourceReceipt(row.getString("handover_id"), row.getString("warehouse_code"), material,
				row.getString("unit"), row.getString("received"), row.getString("reversed"),
				row.getString("receipt_bill_no"), row.getString("receipt_flow_id"), row.getString("reversal_bill_no"),
				row.getString("reversal_flow_id"), row.getString("receipt_plan_state"), row.getString("reversal_plan_state"), shares);
		return new Observed(receipt, row.getBoolean("posted"), originalShares == null || shares != null);
	}

	/** 冻结份额只接受原合同的字符串，不把数字型主键、其他产品或无法解释的快照转成可用数量。 */
	private List<OutsourceShare> readShares(String source, String material) {
		if (source == null || source.length() > 100_000) {
			return null;
		}
		try {
			var entries = json.readTree(source);
			if (entries == null || !entries.isArray() || entries.isEmpty() || entries.size() > 100) {
				return null;
			}
			var shares = new ArrayList<OutsourceShare>(entries.size());
			for (JsonNode entry : entries) {
				if (!entry.path("allocationId").isTextual() || !entry.path("issueId").isTextual()
						|| !entry.path("issueNo").isTextual() || !entry.path("quantity").isTextual()
						|| !entry.path("productCode").isTextual() || !Objects.equals(material, entry.path("productCode").textValue())) {
					return null;
				}
				shares.add(new OutsourceShare(entry.path("issueId").textValue(), entry.path("issueNo").textValue(),
						entry.path("quantity").textValue()));
			}
			return List.copyOf(shares);
		} catch (JsonProcessingException failure) {
			return null;
		}
	}

	/**
	 * @param complete 本工单委外实际入出库是否完整可读
	 * @param receipts 已获原仓查看许可的原实收及红冲
	 */
	record Window(boolean complete, List<OutsourceReceipt> receipts) {
	}

	/** 核对底账和份额时暂存的完整性结果，仅在授权范围内对外展示原件。 */
	private record Observed(OutsourceReceipt receipt, boolean posted, boolean validShares) {
	}
}
