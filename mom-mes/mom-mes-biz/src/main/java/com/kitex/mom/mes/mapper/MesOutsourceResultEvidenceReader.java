package com.kitex.mom.mes.mapper;

import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 只读核验实际工序上由委外原凭证形成、仍在原工序保管的有效实绩。 */
@Repository
@RequiredArgsConstructor
public class MesOutsourceResultEvidenceReader {

	private final JdbcTemplate db;

	/**
	 * 调用方在同一 MES 取证快照内传入已核实际组织的工序。只有末笔原账、签收原件及当前工序投影
	 * 一致时，才认定该工序有仍待转移的委外实绩。空结果表示无经此合同核实的有效实绩。
	 *
	 * @param tenant 当前实际租户
	 * @param factory 当前实际工厂
	 * @param operations 本次取证范围内的实际工序
	 * @return 按实际工序主键索引的委外有效量，采用该原工序的基本单位
	 */
	public Map<Long, BigDecimal> heldQuantities(long tenant, String factory, List<MesProduceTaskEntity> operations) {
		var ids = operations.stream()
				.filter(row -> "PRODUCT".equals(row.getStatus()) && row.getCompleteNum() != null
						&& row.getCompleteNum().signum() > 0)
				.map(MesProduceTaskEntity::getId)
				.toArray(Long[]::new);
		if (ids.length == 0 || !Boolean.TRUE.equals(db.queryForObject("""
				SELECT pg_catalog.to_regprocedure('mom_mes.mom_outsource_result_ready_519()') IS NOT NULL
				""", Boolean.class))) {
			return Map.of();
		}
		if (!Boolean.TRUE.equals(db.queryForObject("SELECT mom_mes.mom_outsource_result_ready_519()", Boolean.class))) {
			return Map.of();
		}
		return db.query("""
				SELECT p.id, e.net_after
				FROM mom_mes.mes_produce_task p
				JOIN LATERAL (
					SELECT e.tenant_id, e.factory_code, e.task_id, e.task_code, e.operation_code,
					       e.custody_id, e.quantity, e.unit, e.net_after, e.status_after
					FROM mom_mes.mes_outsource_result_519 e
					WHERE e.operation_id = p.id
					ORDER BY e.event_no DESC
					LIMIT 1
				) e ON (e.tenant_id, e.factory_code, e.task_code, e.operation_code, e.net_after, e.status_after)
				     = (p.tenant_id, p.factory_code, p.task_code, p.code, p.complete_num, p.status)
				JOIN mom_mes.mes_task t
				  ON (t.id, t.tenant_id, t.factory_code, t.code, t.del_flag, t.resource_type)
				   = (e.task_id, p.tenant_id, p.factory_code, p.task_code, '0', 'APS_BATCH')
				JOIN mom_mes.mes_outsource_custody_518 c
				  ON (c.id, c.tenant_id, c.factory_code, c.mes_operation_id, c.operation_code, c.quantity, c.unit)
				   = (e.custody_id, p.tenant_id, p.factory_code, p.id, p.code, e.quantity, e.unit)
				WHERE p.tenant_id = ? AND p.factory_code = ? AND p.id = ANY (?)
				  AND p.del_flag = '0' AND p.status = 'PRODUCT' AND p.route_execution_schema_version = 'NODE_EXECUTION_V1'
				  AND p.complete_num > 0 AND p.complete_num <= p.notice_num
				  AND coalesce(p.quality_released_num, 0) = 0 AND p.transfer_released_time IS NULL
				""", statement -> {
			statement.setLong(1, tenant);
			statement.setString(2, factory);
			statement.setArray(3, statement.getConnection().createArrayOf("bigint", ids));
		}, rows -> {
			Map<Long, BigDecimal> result = new LinkedHashMap<>();
			while (rows.next()) {
				result.put(rows.getLong("id"), rows.getBigDecimal("net_after"));
			}
			return Map.copyOf(result);
		});
	}
}
