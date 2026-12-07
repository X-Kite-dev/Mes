package com.kitex.mom.mes.mapper;

import com.kitex.mom.mes.dto.MesWipHistoryDTO.Event;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 读取数据库原账投影，所有入口显式传入服务已核的实际组织。 */
@Repository
@RequiredArgsConstructor
public class MesWipHistoryStore {

	private final JdbcTemplate jdbc;

	/** 读取完整历史起点和数据库观察时点，目录缺失由业务层提示。 */
	public LedgerTime time() {
		return jdbc.queryForObject("SELECT * FROM mom_mes.wip_balance_context_560()", (row, index) ->
				new LedgerTime(row.getObject("started_at", LocalDateTime.class), row.getObject("observed_at", LocalDateTime.class)));
	}

	/** 返回有界组内的全部日余额，期间统计不依赖页面当前行。 */
	public List<Balance> balances(Long tenant, String factory, LocalDate from, LocalDate to, String material) {
		return jdbc.query("SELECT * FROM mom_mes.wip_balance_days_560(?,?,?,?,?)", (row, index) ->
				new Balance(row.getString("mat_code"), row.getString("mat_unit"), row.getObject("day", LocalDate.class),
						row.getBigDecimal("line_quantity"), row.getBigDecimal("transit_quantity"),
						row.getBigDecimal("restricted_quantity"), row.getLong("invalid_rows")), tenant, factory, from, to, material);
	}

	/** 按当天同物料及原单位查询精确变动。正式在途动作由原版本关联。 */
	public List<EventRow> evidence(Long tenant, String factory, LocalDate day, String material, String unit, long offset, int size) {
		return jdbc.query("SELECT * FROM mom_mes.wip_balance_evidence_560(?,?,?,?,?,?,?)", (row, index) -> {
			var event = new Event(row.getString("event_id"), row.getObject("occurred_at", LocalDateTime.class),
					row.getString("source_type"), row.getString("side"), row.getString("source_id"), row.getString("source_bill_code"),
					row.getString("report_id"), row.getString("raw_quantity"), text(row.getBigDecimal("quantity_delta")),
					text(row.getBigDecimal("restricted_delta")), row.getBoolean("invalid"), row.getString("stock_status"),
					row.getString("inspection_status"), row.getString("operation_id"), row.getString("operation_code"),
					row.getString("request_id"));
			return new EventRow(event, row.getLong("total"));
		}, tenant, factory, day, material, unit, offset, size);
	}

	private String text(BigDecimal number) {
		return number.stripTrailingZeros().toPlainString();
	}

	/** 同一数据库事务的开账和观察时间。 */
	public record LedgerTime(LocalDateTime openingAt, LocalDateTime observedAt) {
	}

	/** 真实期末量和待核来源数，所有数量使用该行物料原单位。 */
	public record Balance(String material, String unit, LocalDate day, BigDecimal line, BigDecimal transit,
			BigDecimal restricted, long invalidRows) {
	}

	/** 原事件与本页查询范围的完整计数。 */
	public record EventRow(Event event, long count) {
	}
}
