package com.kitex.mom.mes.mapper;

import com.kitex.mom.mes.dto.MesOutsourceResultDTO.Action;
import com.kitex.mom.mes.dto.MesOutsourceResultDTO.Command;
import com.kitex.mom.mes.dto.MesOutsourceResultDTO.Entry;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.Source;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/** 读写委外实绩永久原号，由数据库验证原物并同步工序计数。 */
@Repository
@RequiredArgsConstructor
public class MesOutsourceResultStore {

	private static final String BASE = """
			SELECT id, request_id, custody_id, original_id, application_id, action, actor_id,
			       actor_code, recorded_at, quantity, unit, net_before, net_after, status_after,
			       reason, operation_id, operation_code, scanned_code
			FROM mom_mes.mes_outsource_result_519
			WHERE tenant_id = ? AND factory_code = ?
			""";

	private static final RowMapper<Saved> ROW = (row, index) -> new Saved(
			new Entry(row.getString("id"), row.getString("request_id"), row.getString("custody_id"),
					row.getString("original_id"), row.getString("application_id"), Action.valueOf(row.getString("action")),
					row.getString("actor_code"), row.getObject("recorded_at", LocalDateTime.class).toString(),
					decimal(row.getBigDecimal("quantity")), row.getString("unit"), decimal(row.getBigDecimal("net_before")),
					decimal(row.getBigDecimal("net_after")), row.getString("status_after"), row.getString("reason")),
			row.getLong("actor_id"), row.getString("operation_id"), row.getString("operation_code"),
			row.getString("scanned_code"));

	private final JdbcTemplate db;

	/** 安装完整凭证及守卫后才能读取或提交实绩，缺目录可与空原账区分。 */
	public void requireReady() {
		boolean exists = Boolean.TRUE.equals(db.queryForObject("""
				SELECT pg_catalog.to_regprocedure('mom_mes.mom_outsource_result_ready_519()') IS NOT NULL
				""", Boolean.class));
		require(exists && Boolean.TRUE.equals(db.queryForObject("""
				SELECT mom_mes.mom_outsource_result_ready_519()
				""", Boolean.class)), "委外实绩尚未启用，请核对 V4 第 519 节");
	}

	/**
	 * @param tenant 实际认证租户
	 * @param requestId 并发恢复须保持的原请求号
	 */
	public void lockRequest(long tenant, String requestId) {
		db.queryForObject("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(?, 0))", Integer.class,
				"MES_OUTSOURCE_PRODUCTION_519:" + tenant + ":" + requestId);
	}

	/**
	 * @param source 原工序的实际租户和工厂
	 * @param requestId 原动作请求号
	 * @return 已保存的同组织原号，未写入时为空
	 */
	public Saved byRequest(Source source, String requestId) {
		return db.query(BASE + " AND request_id = ?", ROW, tenant(source), source.factoryCode(), requestId)
				.stream().findFirst().orElse(null);
	}

	/** 同一原号先回读已明确回滚的永久封存，核实实际办理人、原工序和完整正文。 */
	public Denial denied(Source source, String requestId) {
		return db.query("""
				SELECT operation_id, actor_id, actor_code, body_hash, message
				FROM mom_mes.mes_outsource_result_denial_519
				WHERE tenant_id = ? AND factory_code = ? AND request_id = ?
				""", (row, index) -> new Denial(row.getString("operation_id"), row.getLong("actor_id"),
						row.getString("actor_code"), row.getString("body_hash"), row.getString("message")),
				tenant(source), source.factoryCode(), requestId).stream().findFirst().orElse(null);
	}

	/** 在原请求锁内永久封存已确认未受理的原号，防止迟到的同一提交在条件变化后另行记账。 */
	public void close(Source source, String requestId, long actorId, String actor, String hash, String message) {
		require(db.update("""
				INSERT INTO mom_mes.mes_outsource_result_denial_519 (
					tenant_id, factory_code, request_id, operation_id, actor_id, actor_code, body_hash, message
				) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
				""", tenant(source), source.factoryCode(), requestId, Long.parseLong(source.operationId()), actorId,
				actor, hash, message) == 1, "未能永久封存委外实绩原号");
	}

	/** 按原工序锁内分配的顺序读取凭证。时间同刻或调整时仍保留实际办理顺序。 */
	public List<Entry> entries(Source source) {
		return db.query(BASE + " AND operation_id = ? ORDER BY event_no", ROW,
						tenant(source), source.factoryCode(), Long.parseLong(source.operationId()))
				.stream().map(Saved::entry).toList();
	}

	/**
	 * 写入用户动作。真实原签收、状态迁移、计数及时间由同事务数据库守卫派生。
	 *
	 * @param source 当前已核对的实际工序和组织
	 * @param id 本次业务动作的服务端主键
	 * @param command 已验形状的原文
	 * @param actorId 当前实名人员主键
	 * @param actorCode 当前实名账号
	 * @param actorName 办理时的人员名称
	 */
	public void insert(Source source, long id, Command command, long actorId, String actorCode, String actorName) {
		require(db.update("""
				INSERT INTO mom_mes.mes_outsource_result_519 (
					id, tenant_id, factory_code, request_id, custody_id, original_id, application_id,
					action, actor_id, actor_code, actor_name, scanned_code, reason
				) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
				""", id, tenant(source), source.factoryCode(), command.requestId(), Long.parseLong(command.custodyId()),
				nullableId(command.originalId()), nullableId(command.applicationId()), command.action().name(),
				actorId, actorCode, actorName, command.scannedCode(), command.reason()) == 1, "委外实绩原凭证保存失败");
	}

	private static long tenant(Source source) {
		return Long.parseLong(source.tenantId());
	}

	private static Long nullableId(String value) {
		return value == null ? null : Long.valueOf(value);
	}

	private static String decimal(BigDecimal value) {
		return value.stripTrailingZeros().toPlainString();
	}

	/** 同号恢复时保留实际实名主键、原工序及原扫描正文，按原业务命令严格核对。 */
	public record Saved(Entry entry, long actorId, String operationId, String operationCode, String scannedCode) {
	}

	/**
	 * @param operationId 原实际委外工序主键
	 * @param actorId 原本人账号主键
	 * @param actor 原本人账户编码
	 * @param bodyHash 本次固定完整原正文指纹
	 * @param message 已经明确回滚的原拒绝原因
	 */
	public record Denial(String operationId, long actorId, String actor, String bodyHash, String message) {
	}
}
