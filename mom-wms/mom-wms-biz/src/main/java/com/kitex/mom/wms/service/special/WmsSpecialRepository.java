package com.kitex.mom.wms.service.special;

import cn.hutool.core.util.IdUtil;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.InspectionSource;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.Source;
import com.kitex.mom.wms.dto.WmsSpecialMovementDTO.*;
import com.kitex.mom.wms.service.special.WmsSpecialAccess.Scope;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

import static com.kitex.mom.wms.service.special.WmsSpecialRules.*;

/**
 * 特殊收发的冻结原件、规则版本和永久操作凭据持久化；实际库存仍由正式收发引擎处理。
 */
@Repository
@RequiredArgsConstructor
public class WmsSpecialRepository {
	private final JdbcTemplate db;
	private final ObjectMapper json = new ObjectMapper();
	private static final DateTimeFormatter AUDIT_TIME = DateTimeFormatter.ofPattern(
			"uuuu-MM-dd'T'HH:mm:ss.SSSSSS", Locale.ROOT);

	/**
	 * @param receipt      原JSON中的永久办理凭据，不追加派生字段影响回执相等性
	 * @param registeredAt 原操作表实际created_at，保留本地时间及微秒，不转换为终端时区
	 */
	public record RegisteredOperation(Receipt receipt, String registeredAt) {
	}

	/**
	 * @param orderId 原 WMS 外协申请主键
	 * @param warehouseCode 原实际收发仓
	 * @param materialCode 建单时确认的委外加工品编码
	 * @param unit 建单时冻结的加工品基本单位
	 * @param plannedQuantity 按该基本单位冻结的实际 MES 工序下达量
	 */
	record MesOutsourceLink(String orderId, String warehouseCode, String materialCode,
	                       String unit, BigDecimal plannedQuantity) {
	}

	private void lock(String key) {
		require(Boolean.TRUE.equals(db.execute((ConnectionCallback<Boolean>) c -> !c.getAutoCommit())) &&
						"read committed".equals(
								db.queryForObject("SELECT current_setting('transaction_isolation')", String.class)),
				"特殊收发必须在实际READ_COMMITTED事务内办理");
		db.queryForObject("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(?,0))", Integer.class, key);
	}

	public void lockRequest(Scope scope, String request) {
		lock("WMS_SPECIAL_REQUEST:" + scope.tenant() + ":" + request);
	}

	public void lockWarehouse(Scope scope) {
		lock("WMS_SPECIAL_WAREHOUSE:" + scope.tenant() + ":" + scope.factory() + ":" + scope.warehouse());
	}

	/** 原仓锁后、外协原件库存行锁前核定并锁住实际原申请。 */
	void lockOutsourceOrder(Scope scope, String orderId) {
		require(db.queryForList("""
				SELECT 1 FROM mom_wms.wms_special_order
				WHERE id = ? AND tenant_id = ? AND factory_code = ? AND warehouse_code = ? FOR UPDATE
				""", Integer.class, id(orderId), scope.tenant(), scope.factory(), scope.warehouse()).size() == 1,
				"当前原仓未找到待办理的实际外协申请");
	}

	/** 仓锁之后取得同一工厂工序的跨仓锁，与第 516 节的绑定校验采用同一键。 */
	void lockMesOutsource(Long tenant, String factory, long operationId) {
		lock("WMS_MES_OUTSOURCE_516:" + tenant + ":" + factory + ":" + operationId);
	}

	/** 旧库可正常办理原特殊收发。检查函数存在后才调用实际就绪核验。 */
	boolean mesOutsourceReady() {
		return Boolean.TRUE.equals(db.queryForObject("""
				SELECT pg_catalog.to_regprocedure('mom_wms.wms_mes_outsource_ready_516()') IS NOT NULL
				""", Boolean.class)) && Boolean.TRUE.equals(db.queryForObject("""
				SELECT mom_wms.wms_mes_outsource_ready_516()
				""", Boolean.class));
	}

	/**
	 * 只认原 WMS 与 MES 的正式绑定。历史自由文本申请沿原入库规则，已绑定申请要求隔离保护就绪。
	 *
	 * @param scope 已持有原仓锁的实际业务范围
	 * @param order 本次收货的原特殊收发申请
	 * @return 本次加工品须按原件形成待检隔离库存
	 */
	boolean requiresOutsourceInspection(Scope scope, OrderDocument order) {
		if (!text(order.plan().reference()).startsWith("MES-OUTSOURCE:")) {
			return false;
		}
		boolean installed = Boolean.TRUE.equals(db.queryForObject("""
				SELECT pg_catalog.to_regclass('mom_wms.wms_mes_outsource_origin_516') IS NOT NULL
				""", Boolean.class));
		if (!installed) {
			return false;
		}
		boolean linked = Boolean.TRUE.equals(db.queryForObject("""
				SELECT EXISTS (
					SELECT 1 FROM mom_wms.wms_mes_outsource_origin_516
					WHERE tenant_id = ? AND factory_code = ? AND warehouse_code = ? AND wms_order_id = ?
				)
				""", Boolean.class, scope.tenant(), scope.factory(), scope.warehouse(), id(order.id())));
		if (linked) {
			require(outsourceInspectionReady(), "正式委外回货检验尚未启用，请核对V4第517节");
		}
		return linked;
	}

	/** 核准当前库的委外实收入账及原件保护就绪，再使用实际来源登记。 */
	boolean outsourceInspectionReady() {
		return Boolean.TRUE.equals(db.queryForObject("""
				SELECT pg_catalog.to_regprocedure('mom_wms.wms_outsource_inspection_ready_517()') IS NOT NULL
				""", Boolean.class)) && Boolean.TRUE.equals(db.queryForObject("""
				SELECT mom_wms.wms_outsource_inspection_ready_517()
				""", Boolean.class));
	}

	/**
	 * @param tenant 实际租户
	 * @param factory 实际工厂
	 * @param flowId 精确实收流水主键，或与 billNo 二选一
	 * @param billNo 原建议检验单据的实际入库单号
	 * @return 仍保留完整隔离原件的收货事实。仓库授权由调用方核定
	 */
	List<InspectionSource> inspectableOutsourceSources(Long tenant, String factory, Long flowId, String billNo) {
		require((flowId == null) != (billNo == null), "须选择实际流水或填写原收货单号");
		String condition = flowId == null ? "r.bill_no = ?" : "r.flow_id = ?";
		return db.query("""
				SELECT r.*
				FROM mom_wms.wms_outsource_receipt_517 r
				JOIN mom_wms.wms_live_stock s
					ON (s.id, s.tenant_id, s.factory_code, s.warehouse_code, s.source_in_bill_id,
						s.source_in_bill_detail_id, s.mat_code, s.mat_unit)
					= (r.stock_id, r.tenant_id, r.factory_code, r.warehouse_code, r.bill_id,
						r.bill_detail_id, r.material_code, r.unit)
				WHERE r.tenant_id = ? AND r.factory_code = ?
					AND s.del_flag = '0' AND s.status = 1 AND s.quality_status = 'ISOLATED'
					AND s.quality_source_type = 'WMS_OUTSOURCE_OUTPUT'
					AND s.quality_source_id = r.bill_detail_id::text AND s.is_quality_test = '1'
					AND s.quality_hold_no = 'OUTSOURCE:' || r.bill_detail_id::text
					AND s.quality_result IS NULL AND s.quality_task_id IS NULL
					AND coalesce(s.mat_batch, '') = coalesce(r.batch_no, '')
					AND coalesce(s.mat_barcode, '') = coalesce(r.barcode, '')
					AND s.serial_managed IS NOT DISTINCT FROM r.serial_managed
					AND s.supplier_code = r.supplier_code
					AND s.mat_produce_date IS NOT DISTINCT FROM r.produced_at
					AND s.mat_num::text::numeric = r.quantity
					AND %s
				ORDER BY r.flow_id LIMIT 201
				""".formatted(condition), this::inspectionSource, tenant, factory, flowId == null ? billNo : flowId);
	}

	private InspectionSource inspectionSource(ResultSet row, int rowNum) throws SQLException {
		return new InspectionSource(row.getString("tenant_id"), row.getString("factory_code"),
				row.getString("warehouse_code"), row.getString("order_id"), row.getString("operation_id"),
				row.getString("flow_id"), row.getString("stock_id"), row.getString("bill_id"), row.getString("bill_no"),
				row.getString("bill_detail_id"), row.getString("material_code"), row.getString("material_name"),
				row.getString("unit"), number(row.getBigDecimal("quantity")), row.getString("batch_no"),
				row.getString("barcode"), row.getBoolean("serial_managed"), row.getString("supplier_code"),
				row.getString("produced_at"));
	}

	/** 只读同组织工序的正式绑定，包含可替换的终止历史。 */
	List<MesOutsourceLink> mesOutsourceLinks(Long tenant, String factory, long operationId) {
		return db.query("""
				SELECT wms_order_id, warehouse_code, material_code, material_unit, planned_qty
				FROM mom_wms.wms_mes_outsource_origin_516
				WHERE tenant_id = ? AND factory_code = ? AND mes_operation_id = ?
				ORDER BY warehouse_code COLLATE "C", wms_order_id
				""", (r, n) -> new MesOutsourceLink(r.getString("wms_order_id"), r.getString("warehouse_code"),
						r.getString("material_code"), r.getString("material_unit"), r.getBigDecimal("planned_qty")),
				tenant, factory, operationId);
	}

	/** 在工序锁内跨仓核对当前有效申请。关闭仍保留原工序的正式执行归属。 */
	boolean hasActiveMesOutsource(Scope scope, long operationId) {
		return Boolean.TRUE.equals(db.queryForObject("""
				SELECT EXISTS (
					SELECT 1
					FROM mom_wms.wms_mes_outsource_origin_516 origin
					JOIN mom_wms.wms_special_order native_order ON native_order.id = origin.wms_order_id
					WHERE origin.tenant_id = ? AND origin.factory_code = ? AND origin.mes_operation_id = ?
						AND native_order.state NOT IN ('REJECTED', 'CANCELLED')
				)
				""", Boolean.class, scope.tenant(), scope.factory(), operationId));
	}

	/** 同原申请和永久建单凭据一起提交正式委外来源。 */
	void insertMesOutsourceLink(Scope scope, String orderId, Source source, BigDecimal plannedQuantity) {
		require(db.update("""
				INSERT INTO mom_wms.wms_mes_outsource_origin_516 (
					wms_order_id, tenant_id, factory_code, warehouse_code, mes_operation_id, mes_task_id,
					operation_code, task_code, source_route_node_code, aps_operation_id,
					material_code, material_unit, planned_qty
				) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
				""", id(orderId), scope.tenant(), scope.factory(), scope.warehouse(), id(source.operationId()),
				id(source.taskId()), source.operationCode(), source.taskCode(), source.routeNodeCode(),
				id(source.apsOperationId()), source.materialCode(), source.unit(), plannedQuantity) == 1,
				"MES委外原工序绑定保存未确认");
	}

	/** 核对关闭回执来自同组织实际登记的原指令、人员及非库存凭证。 */
	boolean matchesMesOutsourceClosure(Scope scope, Receipt closure) {
		return Boolean.TRUE.equals(db.queryForObject("""
				SELECT EXISTS (
					SELECT 1
					FROM mom_wms.wms_special_operation
					WHERE tenant_id = ? AND factory_code = ? AND warehouse_code = ? AND order_id = ?
						AND request_id = ? AND actor = ? AND action = 'CLOSE' AND status = 'REGISTERED'
						AND in_bill_id IS NULL AND out_bill_id IS NULL AND end_reason IS NULL
						AND command_json = CAST(? AS jsonb)
				)
				""", Boolean.class, scope.tenant(), scope.factory(), scope.warehouse(), id(closure.orderId()),
				closure.requestId(), closure.operatorCode(), encode(closure.original())));
	}

	public String encode(Object value) {
		try {
			return json.writeValueAsString(value);
		} catch (Exception e) {
			throw new IllegalStateException("特殊收发原文无法编码", e);
		}
	}

	public <T> T decode(String value, Class<T> type) {
		try {
			return json.readValue(value, type);
		} catch (Exception e) {
			throw new IllegalStateException("特殊收发持久凭据不完整", e);
		}
	}

	public List<Rule> defaultRules() {
		return Arrays.stream(Kind.values()).map(k -> new Rule(k, false, true, true, true)).toList();
	}

	public PolicySnapshot policy(Scope scope) {
		var rows = db.query("SELECT version,rules_json::text FROM mom_wms.wms_special_policy WHERE " +
				"tenant_id=? AND factory_code=? AND warehouse_code=?", (r, n) -> {
			try {
				return new PolicySnapshot(1, scope.tenant().toString(), scope.factory(), scope.warehouse(),
						r.getString(1), json.readValue(r.getString(2), new TypeReference<List<Rule>>() {
				}));
			} catch (Exception e) {
				throw new IllegalStateException("特殊收发规则无法完整读取", e);
			}
		}, scope.tenant(), scope.factory(), scope.warehouse());
		require(rows.size() <= 1, "仓库特殊收发规则不唯一");
		return rows.isEmpty() ? new PolicySnapshot(1, scope.tenant().toString(), scope.factory(),
				scope.warehouse(),
				"0", defaultRules()) : rows.get(0);
	}

	public PolicySnapshot savePolicy(Scope scope, String version, List<Rule> rules) {
		int count;
		if ("0".equals(version)) {
			count = db.update("INSERT INTO mom_wms.wms_special_policy(tenant_id,factory_code," +
							"warehouse_code,version,rules_json,updated_by) VALUES(?,?,?,1,?::jsonb,?) ON " +
							"CONFLICT DO NOTHING", scope.tenant(), scope.factory(), scope.warehouse(), encode(rules),
					scope.operator());
		} else {
			count = db.update("UPDATE mom_wms.wms_special_policy SET version=version+1,rules_json=?::jsonb," +
							"updated_by=?,updated_at=CURRENT_TIMESTAMP WHERE tenant_id=? AND " +
							"factory_code=? AND warehouse_code=? AND version=?", encode(rules), scope.operator(),
					scope.tenant(), scope.factory(), scope.warehouse(), id(version));
		}
		require(count == 1, "规则已更新，请重新读取后核对修改");
		return policy(scope);
	}

	public OrderDocument order(Scope scope, String orderId) {
		id(orderId);
		var rows = db.query("SELECT * FROM mom_wms.wms_special_order WHERE id=? AND tenant_id=? AND " +
						"factory_code=? AND warehouse_code=?",
				(r, n) -> new OrderDocument(r.getString("id"), r.getString("tenant_id"),
						r.getString("factory_code"),
						r.getString("warehouse_code"), decode(r.getString("plan_json"), Plan.class),
						decode(r.getString("rule_json"), Rule.class), r.getString("policy_version"),
						r.getString("state"), r.getString("version"), r.getString("created_by"),
						r.getString("reviewed_by"), r.getTimestamp("created_at").toLocalDateTime().toString()),
				id(orderId), scope.tenant(), scope.factory(), scope.warehouse());
		require(rows.size() <= 1, "特殊收发申请不唯一");
		return rows.isEmpty() ? null : rows.get(0);
	}

	public OrderDocument insertOrder(Scope scope, Plan plan, Rule rule, String policyVersion) {
		String orderId = Long.toString(IdUtil.getSnowflakeNextId());
		require(db.update("INSERT INTO mom_wms.wms_special_order(id,tenant_id,factory_code," +
								"warehouse_code,kind,direction,plan_json,rule_json,policy_version,state," +
								"version,created_by) " +
								"VALUES(?,?,?,?,?,?,?::jsonb,?::jsonb,?,'PENDING',1,?)", id(orderId),
						scope.tenant(), scope.factory(), scope.warehouse(), plan.kind().name(), plan.direction().name(),
						encode(plan), encode(rule), id(policyVersion), scope.operator()) == 1,
				"特殊收发申请保存未确认");
		var actual = order(scope, orderId);
		require(actual != null && actual.plan().equals(plan) && actual.rule().equals(rule) &&
						actual.policyVersion().equals(policyVersion) && actual.createdBy().equals(scope.operator()) &&
						"PENDING".equals(actual.state()) && "1".equals(actual.version()),
				"申请实际保存内容不一致，已回滚");
		return actual;
	}

	public OrderDocument advance(Scope scope, String orderId, String version, String state, String reviewer) {
		require(db.update("UPDATE mom_wms.wms_special_order SET state=?,reviewed_by=?," +
						"version=version+1,updated_at=CURRENT_TIMESTAMP WHERE id=? AND tenant_id=? " +
						"AND factory_code=? AND warehouse_code=? AND version=?", state, reviewer, id(orderId),
				scope.tenant(),
				scope.factory(), scope.warehouse(), id(version)) == 1, "申请已变化，请刷新原单后办理");
		return order(scope, orderId);
	}

	public Receipt operation(Scope scope, String requestId) {
		var rows = db.query("SELECT result_json::text FROM mom_wms.wms_special_operation WHERE " +
						"tenant_id=? AND request_id=?", (r, n) -> decode(r.getString(1), Receipt.class), scope.tenant(),
				requestId);
		require(rows.size() <= 1, "原请求存在多份凭据");
		return rows.isEmpty() ? null : rows.get(0);
	}

	/**
	 * @param scope   原实际组织与仓库
	 * @param orderId 原申请身份
	 * @return 已核原记录及登记时间的完整回执集合；不改变原JSON参与幂等回读
	 */
	public List<Receipt> operations(Scope scope, String orderId) {
		return registeredOperations(scope, orderId).stream().map(RegisteredOperation::receipt).toList();
	}

	/**
	 * 同一读取取得原凭据与实际登记时间，防止按版本、终端当前时间或首次入库时间补造履历。
	 *
	 * @param scope   已获准读取的实际租户、工厂与仓库
	 * @param orderId 原申请身份；完整记录超过10000条时明确拒绝，不截成看似完整的时间轴
	 * @return 按永久记录ID顺序排列的原凭据及登记时间
	 */
	public List<RegisteredOperation> registeredOperations(Scope scope, String orderId) {
		var rows = db.query("SELECT request_id,result_json::text,created_at " +
						"FROM mom_wms.wms_special_operation WHERE " +
						"tenant_id=? AND factory_code=? AND warehouse_code=? AND order_id=? ORDER BY " +
						"id LIMIT 10001", (r, n) -> {
					var receipt = decode(r.getString(2), Receipt.class);
					// timestamp without time zone直接读取本地时间，避免经JVM默认时区转换历史登记值。
					var registeredAt = r.getObject(3, LocalDateTime.class);
					require(receipt != null && Objects.equals(receipt.requestId(), r.getString(1)) &&
							registeredAt != null, "永久操作凭据或登记时间不完整，请核对原记录");
					return new RegisteredOperation(receipt, registeredAt.format(AUDIT_TIME));
				}, scope.tenant(),
				scope.factory(),
				scope.warehouse(), id(orderId));
		require(rows.size() <= 10000, "单据作业记录超过完整读取上限，请联系管理员核对");
		return rows;
	}

	public void insertOperation(Scope scope, Command command, Receipt receipt) {
		boolean physical = receipt.billId() != null;
		boolean inbound = physical && receipt.flows().get(0).direction() == Direction.IN;
		require(db.update("INSERT INTO mom_wms.wms_special_operation(id,tenant_id,request_id," +
						"factory_code,warehouse_code,actor,action,command_json,status,order_id," +
						"in_bill_id,out_bill_id,end_reason,result_json) VALUES(?,?,?,?,?,?,?," +
						"?::jsonb,?,?,?,?,?,?::jsonb)", IdUtil.getSnowflakeNextId(), scope.tenant(),
				command.requestId(),
				scope.factory(), scope.warehouse(), scope.operator(), command.action().name(), encode(command),
				receipt.status(), "REGISTERED".equals(receipt.status()) ? id(receipt.orderId()) : null,
				inbound ? id(receipt.billId()) : null, physical && !inbound ? id(receipt.billId()) : null,
				receipt.endReason(), encode(receipt)) == 1, "永久办理凭据保存未确认");
		require(receipt.equals(operation(scope, command.requestId())), "永久办理凭据回读不一致，整笔操作已回滚");
	}

	public List<String> list(Scope scope, String kind, String state, String reference, int page, int size) {
		return db.query("SELECT id FROM mom_wms.wms_special_order WHERE tenant_id=? AND " +
						"factory_code=? AND warehouse_code=? AND (?='' OR kind=?) AND (?='' OR " +
						"state=?) AND (?='' OR plan_json->>'reference' ILIKE ?) ORDER BY id DESC " +
						"LIMIT ? OFFSET ?", (r, n) -> r.getString(1), scope.tenant(), scope.factory(),
				scope.warehouse(), kind,
				kind, state, state, reference, "%" + reference + "%", size, (page - 1) * size);
	}

	public long count(Scope scope, String kind, String state, String reference) {
		return Objects.requireNonNull(
				db.queryForObject("SELECT count(*) FROM mom_wms.wms_special_order WHERE tenant_id=? AND " +
								"factory_code=? AND warehouse_code=? AND (?='' OR kind=?) AND (?='' OR " +
								"state=?) AND (?='' OR plan_json->>'reference' ILIKE ?)", Long.class, scope.tenant(),
						scope.factory(), scope.warehouse(), kind, kind, state, state, reference,
						"%" + reference + "%"));
	}
}
