package com.kitex.mom.mes.mapper;

import com.kitex.mom.mes.dto.MesOutsourceTransferDTO.Action;
import com.kitex.mom.mes.dto.MesOutsourceTransferDTO.Command;
import com.kitex.mom.mes.dto.MesOutsourceTransferDTO.Entry;
import com.kitex.mom.mes.dto.MesOutsourceTransferDTO.Original;
import com.kitex.mom.mes.dto.MesOutsourceTransferDTO.TransferStatus;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.Source;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/** 按实际组织读委外转序原账，在同一事务完成原号登记和原生库存出入。 */
@Repository
@RequiredArgsConstructor
public class MesOutsourceTransferStore {

	private static final String EVENTS = """
			SELECT t.id, t.request_id, t.result_id, t.custody_id, t.transfer_id, t.action, t.status_after,
			       t.target_arrange_id, t.target_arrange_code, t.target_operation_code, t.target_node_code,
			       t.target_site_code, t.target_site_name, t.observed_site_code, t.stock_id, t.flow_id,
			       t.actor_id, t.actor_code,
			       t.quantity, t.unit, t.scanned_code, t.reason, t.recorded_at, r.operation_code
			FROM mom_mes.mes_outsource_transfer_520 t
			JOIN mom_mes.mes_outsource_result_519 r ON (r.id, r.tenant_id, r.factory_code) = (t.result_id, t.tenant_id, t.factory_code)
			WHERE t.tenant_id = ? AND t.factory_code = ?
			""";

	private static final RowMapper<Saved> EVENT = (row, index) -> new Saved(
			new Entry(row.getString("id"), row.getString("request_id"), row.getString("result_id"),
					row.getString("custody_id"), row.getString("transfer_id"), Action.valueOf(row.getString("action")),
					TransferStatus.valueOf(row.getString("status_after")), row.getString("target_arrange_id"),
					row.getString("target_arrange_code"), row.getString("target_operation_code"),
					row.getString("target_node_code"), row.getString("target_site_code"), row.getString("target_site_name"),
					row.getString("observed_site_code"), row.getString("stock_id"), row.getString("flow_id"),
					row.getString("actor_code"),
					decimal(row.getBigDecimal("quantity")), row.getString("unit"), row.getString("reason"),
					row.getObject("recorded_at", LocalDateTime.class).toString()),
			row.getString("operation_code"), row.getLong("actor_id"), row.getString("scanned_code"));

	private final JdbcTemplate db;

	/** 缺升级和空原账分别处理。未完整部署时不执行库存变化。 */
	public void requireReady() {
		boolean exists = Boolean.TRUE.equals(db.queryForObject("""
				SELECT pg_catalog.to_regprocedure('mom_mes.mom_outsource_transfer_ready_520()') IS NOT NULL
				""", Boolean.class));
		require(exists && Boolean.TRUE.equals(db.queryForObject("""
				SELECT mom_mes.mom_outsource_transfer_ready_520()
				""", Boolean.class)), "委外实物转序尚未启用，请核对 V4 第 520 节");
	}

	/** 重试和首次提交使用同一实际组织原号锁，键的组成与两张凭证表一致。 */
	public void lockRequest(long tenant, String factory, String requestId) {
		db.queryForObject("""
				SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(
				    'MES_OUTSOURCE_TRANSFER_520:' || jsonb_build_array(?::bigint, ?::text, ?::text)::text, 0
				))
				""", Integer.class, tenant, factory, requestId);
	}

	/** 按原号回读该组织的不可变凭证，调用方核对实际人员及原文。 */
	public Saved byRequest(long tenant, String factory, String requestId) {
		return db.query(EVENTS + " AND t.request_id = ?", EVENT, tenant, factory, requestId)
				.stream().findFirst().orElse(null);
	}

	/** 按实际签收的业务顺序回读每次出入和原退回历史。 */
	public List<Entry> events(Source source) {
		return db.query(EVENTS + " AND t.operation_id = ? ORDER BY t.custody_id, t.event_no", EVENT,
				tenant(source), source.factoryCode(), operation(source)).stream().map(Saved::entry).toList();
	}

	/** 仅列出未冲销的原确认。待冲销和仍在转序中的原件可以查看其实际状态。 */
	public List<Original> originals(Source source, boolean operationActive, boolean targetsAvailable) {
		return db.query("""
				SELECT e.id AS result_id, c.id AS custody_id, c.quantity, c.unit, c.site_code, c.site_name,
				       c.scanned_code, c.received_at,
				       EXISTS (SELECT 1 FROM mom_mes.mes_outsource_result_519 a
				         WHERE a.original_id = e.id AND a.action = 'APPLY'
				           AND NOT EXISTS (SELECT 1 FROM mom_mes.mes_outsource_result_519 x WHERE x.application_id = a.id)
				       ) AS pending_reversal,
				       EXISTS (SELECT 1 FROM mom_mes.mes_outsource_transfer_520 a
				         WHERE a.result_id = e.id AND a.action = 'DISPATCH'
				           AND NOT EXISTS (SELECT 1 FROM mom_mes.mes_outsource_transfer_520 x
				             WHERE x.transfer_id = a.id AND x.action = 'RECEIVE_RETURN')
				       ) AS current_transfer
				FROM mom_mes.mes_outsource_result_519 e
				JOIN mom_mes.mes_outsource_custody_518 c ON (c.id, c.tenant_id, c.factory_code)
				    = (e.custody_id, e.tenant_id, e.factory_code)
				WHERE (e.tenant_id, e.factory_code, e.operation_id, e.action) = (?, ?, ?, 'CONFIRM')
				  AND NOT EXISTS (SELECT 1 FROM mom_mes.mes_outsource_result_519 x
				    WHERE x.original_id = e.id AND x.action = 'APPROVE')
				ORDER BY c.received_at, c.id
				""", (row, index) -> {
			String blocked = null;
			if (row.getBoolean("pending_reversal")) {
				blocked = "原确认有待审冲销";
			}
			else if (row.getBoolean("current_transfer")) {
				blocked = "已有转序，可接着办理原单";
			}
			else if (!operationActive) {
				blocked = "原工序已结束或原工单未下达";
			}
			else if (!targetsAvailable) {
				blocked = "暂无可接收的直接后继派工";
			}
			return new Original(row.getString("result_id"), row.getString("custody_id"),
					decimal(row.getBigDecimal("quantity")), row.getString("unit"), row.getString("site_code"),
					row.getString("site_name"), row.getString("scanned_code"),
					row.getObject("received_at", LocalDateTime.class).toString(), blocked == null, blocked);
		}, tenant(source), source.factoryCode(), operation(source));
	}

	/** 对已永久封存的相同请求回读拒绝事实，调用方核对原人、工序和正文。 */
	public Denial denied(long tenant, String factory, String requestId) {
		return db.query("""
				SELECT actor_id, actor_code, body_hash, message
				FROM mom_mes.mes_outsource_transfer_denial_520
				WHERE tenant_id = ? AND factory_code = ? AND request_id = ?
				""", (row, index) -> new Denial(row.getLong("actor_id"),
						row.getString("actor_code"), row.getString("body_hash"), row.getString("message")),
				tenant, factory, requestId).stream().findFirst().orElse(null);
	}

	/** 已回滚的业务拒绝封存在原号锁内，避免晚到的同一原文另行记账。 */
	public void close(Source source, String requestId, long actorId, String actor, String hash, String message) {
		require(db.update("""
				INSERT INTO mom_mes.mes_outsource_transfer_denial_520 (
				    tenant_id, factory_code, request_id, operation_id, actor_id, actor_code, body_hash, message
				) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
				""", tenant(source), source.factoryCode(), requestId, operation(source), actorId, actor, hash, message) == 1,
				"未能永久封存委外转序原号");
	}

	/**
	 * 按实际委外确认和目标登记动作后，由同事务函数生成库存证据。动作的可否、数量、组织和实际目标由锁内决定。
	 *
	 * @param source 原委外工序和组织
	 * @param eventId 本次动作主键
	 * @param flowId 本次实际出入流水主键；不发生库内变化时数据库保持该引用为空
	 * @param command 已校验形状的现场原文
	 * @param actorId 实际操作人员主键
	 * @param actorCode 实际操作账号
	 */
	public void post(Source source, long eventId, long flowId, Command command, long actorId, String actorCode) {
		require(db.update("""
				INSERT INTO mom_mes.mes_outsource_transfer_520 (
				    id, tenant_id, factory_code, request_id, operation_id, result_id, transfer_id,
				    action, target_arrange_id, target_site_code, scanned_code, observed_site_code, reason,
				    actor_id, actor_code, flow_id
				) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
				""", eventId, tenant(source), source.factoryCode(), command.requestId(), operation(source),
				Long.parseLong(command.resultId()), idOrNull(command.transferId()), command.action().name(),
				idOrNull(command.targetArrangeId()), command.targetSiteCode(), command.scannedCode(),
				command.observedSiteCode(), command.reason(),
				actorId, actorCode, flowId) == 1, "委外实物转序原账写入失败");
		// 在顶层语句应用库存变动，原生出入库保护能采集真实的数量前后值。
		require(Boolean.TRUE.equals(db.queryForObject("SELECT mom_mes.post_outsource_transfer_520(?)",
				Boolean.class, eventId)), "委外转序库存过账失败，整笔回滚");
	}

	private static Long idOrNull(String id) {
		return id == null ? null : Long.valueOf(id);
	}

	private static long tenant(Source source) {
		return Long.parseLong(source.tenantId());
	}

	private static long operation(Source source) {
		return Long.parseLong(source.operationId());
	}

	private static String decimal(BigDecimal quantity) {
		return quantity.stripTrailingZeros().toPlainString();
	}

	/** 对外事件和仅用于原号复核的办理人、扫码及工序身份。 */
	public record Saved(Entry entry, String operationCode, long actorId, String scannedCode) {
	}

	/** 原号、原工序和办理人一致时才可读回已封存的未成交原因。 */
	public record Denial(long actorId, String actorCode, String bodyHash, String message) {
	}
}
