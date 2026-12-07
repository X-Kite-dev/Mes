package com.kitex.mom.mes.mapper;

import com.kitex.mom.mes.dto.MesOutsourceCustodyDTO.Accepted;
import com.kitex.mom.mes.dto.MesOutsourceCustodyDTO.Receive;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.Source;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/** 以原实发主键和签收请求号查询委外实物的永久凭证。 */
@Repository
@RequiredArgsConstructor
public class MesOutsourceCustodyLedger {

	private static final String SELECT = """
			SELECT id, move_id, request_id, mes_operation_id, operation_code, site_code, site_name,
			       scanned_code, received_by, stock_id, flow_id, quantity, unit, received_at
			FROM mom_mes.mes_outsource_custody_518
			WHERE tenant_id = ? AND factory_code = ?
			""";

	private static final RowMapper<Entry> ROW = (row, index) -> new Entry(
			new Accepted(row.getString("id"), row.getString("move_id"), row.getString("request_id"),
					row.getString("stock_id"), row.getString("flow_id"), row.getString("site_code"),
					row.getString("site_name"), row.getBigDecimal("quantity").stripTrailingZeros().toPlainString(),
					row.getString("unit"), row.getObject("received_at", LocalDateTime.class).toString()),
			row.getString("mes_operation_id"), row.getString("operation_code"), row.getString("scanned_code"),
			row.getString("received_by"));

	private final JdbcTemplate db;

	/** 显式核对完整保管协议已安装，避免把未启用的目录当作没有实发或签收。 */
	public void requireReady() {
		boolean installed = Boolean.TRUE.equals(db.queryForObject("""
				SELECT pg_catalog.to_regprocedure('mom_mes.mes_outsource_custody_ready_518()') IS NOT NULL
				""", Boolean.class));
		require(installed && Boolean.TRUE.equals(db.queryForObject("""
				SELECT mom_mes.mes_outsource_custody_ready_518()
				""", Boolean.class)), "委外实物回接尚未启用，请核对V4第518节");
	}

	/** 同租户请求号统一串行化，保证成功但应答未知时只认原入账。 */
	public void lockRequest(long tenant, String requestId) {
		db.queryForObject("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(?, 0))",
				Integer.class, "MES_OUTSOURCE_CUSTODY_518:" + tenant + ":" + requestId);
	}

	/** 已取工单锁后尝试原件标识锁，避免与同厂其他扫码作业互相等待。 */
	public void lockSerial(Source source, String barcode) {
		// 原标识锁返回 void，争抢失败会抛出异常并回滚。查询常量仅用于触发原锁函数。
		db.queryForObject("""
				SELECT 1 FROM mom_mes.mom_try_lock_binding_identifier(?, ?, ?)
				""", Integer.class, tenant(source), source.factoryCode(), barcode);
		boolean exists = Boolean.TRUE.equals(db.queryForObject("""
				SELECT EXISTS (
					SELECT 1 FROM mom_mes.mes_warehouse_live_stock
					WHERE tenant_id = ? AND factory_code = ? AND mat_barcode = ? AND del_flag = '0' AND num > 0
				)
				""", Boolean.class, tenant(source), source.factoryCode(), barcode));
		require(!exists, "同厂该实物码仍有线边在库量，请沿其原账核对后再签收");
	}

	/** 按当前实际组织和原请求查原号，不从其他工厂推断结果。 */
	public Entry byRequest(Source source, String requestId) {
		return db.query(SELECT + " AND request_id = ?", ROW, tenant(source), source.factoryCode(), requestId)
				.stream().findFirst().orElse(null);
	}

	/** 在原工单业务锁内核对同一份 WMS 实发的签收情况。 */
	public Entry byMove(Source source, long moveId) {
		return db.query(SELECT + " AND move_id = ?", ROW, tenant(source), source.factoryCode(), moveId)
				.stream().findFirst().orElse(null);
	}

	/** 用真实签收主键读取实际已签份额，调用方继续核对原工序任务。 */
	public Entry byId(Source source, long id) {
		return db.query(SELECT + " AND id = ?", ROW, tenant(source), source.factoryCode(), id)
				.stream().findFirst().orElse(null);
	}

	/** @return 当前真实工序的所有实际入库回执 */
	public List<Entry> byOperation(Source source) {
		return db.query(SELECT + " AND mes_operation_id = ? ORDER BY received_at, id",
				ROW, tenant(source), source.factoryCode(), Long.parseLong(source.operationId()));
	}

	/**
	 * 重排读取实际回厂签收。即使记产量后来冲回零，原件仍归实际工序保管。
	 *
	 * @param tenantId 当前计划范围的租户
	 * @param factory 同一计划范围的工厂
	 * @param operationIds 同一范围内真实工序主键全集
	 * @return 已发生实物签收的工序主键，未安装委外交接的库没有此类事实
	 */
	public Set<Long> operationsWithCustody(long tenantId, String factory, List<Long> operationIds) {
		if (operationIds.isEmpty() || !Boolean.TRUE.equals(db.queryForObject("""
				SELECT pg_catalog.to_regclass('mom_mes.mes_outsource_custody_518') IS NOT NULL
				""", Boolean.class))) {
			return Set.of();
		}
		return Set.copyOf(db.query("""
				SELECT DISTINCT mes_operation_id
				FROM mom_mes.mes_outsource_custody_518
				WHERE tenant_id = ? AND factory_code = ? AND mes_operation_id = ANY (?)
				""", statement -> {
			statement.setLong(1, tenantId);
			statement.setString(2, factory);
			statement.setArray(3, statement.getConnection().createArrayOf("bigint", operationIds.toArray(Long[]::new)));
		}, (row, index) -> row.getLong("mes_operation_id")));
	}

	/** 写入同事务内已真实产生的原库存、入库流水及其签收人员。 */
	public void insert(long id, Source source, Receive command, String siteName, String receiver,
	                   long stockId, long flowId, BigDecimal quantity, String unit) {
		require(db.update("""
				INSERT INTO mom_mes.mes_outsource_custody_518 (
					id, tenant_id, factory_code, move_id, request_id, mes_operation_id, operation_code,
					site_code, site_name, scanned_code, received_by, stock_id, flow_id, quantity, unit
				) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
				""", id, tenant(source), source.factoryCode(), Long.parseLong(command.moveId()), command.requestId(),
				Long.parseLong(source.operationId()), source.operationCode(), command.siteCode(), siteName,
				command.scannedCode(), receiver, stockId, flowId, quantity, unit) == 1, "委外原实物签收回执保存失败");
	}

	private static long tenant(Source source) {
		return Long.parseLong(source.tenantId());
	}

	/**
	 * @param accepted 实际入库回执
	 * @param operationId 原实际工序主键
	 * @param operationCode 原实际工序任务号
	 * @param scannedCode 首次提交使用的实物证据
	 * @param receiver 实际签收账号
	 */
	public record Entry(Accepted accepted, String operationId, String operationCode, String scannedCode, String receiver) {
	}
}
