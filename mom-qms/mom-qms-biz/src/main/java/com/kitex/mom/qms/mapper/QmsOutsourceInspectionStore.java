package com.kitex.mom.qms.mapper;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.qms.dto.inspection.QmsOutsourceInspectionDTO.Proof;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.InspectionSource;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/** 委外实收与原来料检验的精确关联、永久登记参数及终判证据。 */
@Repository
@RequiredArgsConstructor
public class QmsOutsourceInspectionStore {

	public static final String SOURCE_TYPE = "WMS_OUTSOURCE_OUTPUT";
	public static final String LEGACY_TASKS = """
			NOT EXISTS (SELECT 1 FROM mom_qms.qms_outsource_inspection_517 source
			             WHERE source.task_id = qms_inspection_purchase_task.id)
			""";
	public static final String SCOPED_TASKS = """
			NOT EXISTS (SELECT 1 FROM mom_qms.qms_outsource_inspection_517 source
			             WHERE source.task_id = qms_inspection_purchase_task.id
			               AND (source.tenant_id <> {0} OR source.factory_code <> {1}))
			""";

	private static final String SELECT = """
			SELECT task_id, flow_id, tenant_id, factory_code, warehouse_code, order_id, stock_id, quantity, unit,
			       source_json, requested_standard_id, sample_population, requested_sample_count, decision, decided_at
			  FROM mom_qms.qms_outsource_inspection_517
			""";

	private static final RowMapper<Binding> ROW = (rs, index) -> new Binding(rs.getLong("task_id"),
			rs.getLong("flow_id"), rs.getLong("tenant_id"), rs.getString("factory_code"),
			rs.getString("warehouse_code"), rs.getLong("order_id"), rs.getLong("stock_id"),
			rs.getBigDecimal("quantity"), rs.getString("unit"), rs.getString("source_json"),
			rs.getObject("requested_standard_id", Long.class), rs.getInt("sample_population"),
			rs.getObject("requested_sample_count", Integer.class), rs.getString("decision"),
			rs.getObject("decided_at", LocalDateTime.class));

	private final JdbcTemplate jdbc;

	/** 旧库只执行目录探测，避免尝试读未安装的表导致原来料事务中止。 */
	public boolean installed() {
		return Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT to_regclass('mom_qms.qms_outsource_inspection_517') IS NOT NULL", Boolean.class));
	}

	/** 显式委外接口只信任已安装完整数据库约束的凭证。 */
	public void requireReady() {
		boolean hasCheck = Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT to_regprocedure('mom_qms.qms_outsource_inspection_ready_517()') IS NOT NULL",
				Boolean.class));
		if (!hasCheck || !Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT mom_qms.qms_outsource_inspection_ready_517()", Boolean.class))) {
			throw new CheckedException("委外实收检验数据库保护未就绪，请核对 V4 第 517 节");
		}
	}

	/**
	 * 同一原流水的登记在创建原生任务前串行化，唯一约束作为永久保护。
	 *
	 * @param flowId 已经由 WMS 核验的实际收货流水主键
	 */
	public void lockFlow(long flowId) {
		jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",
				"QMS-OUTSOURCE-INSPECTION:" + flowId);
	}

	/** 按已核实组织回读同流登记；原请求参数用于同参幂等校验。 */
	public Binding findFlow(long tenantId, String factory, long flowId) {
		return jdbc.query(SELECT + " WHERE tenant_id = ? AND factory_code = ? AND flow_id = ?",
				ROW, tenantId, factory, flowId).stream().findFirst().orElse(null);
	}

	/** 按当前组织读取精确任务；录入测量和终判共享该行的事务排他锁。 */
	public Binding findTask(long tenantId, String factory, long taskId, boolean lock) {
		String sql = SELECT + " WHERE tenant_id = ? AND factory_code = ? AND task_id = ?";
		if (lock) {
			sql += " FOR UPDATE";
		}
		return jdbc.query(sql, ROW, tenantId, factory, taskId).stream().findFirst().orElse(null);
	}

	/** 原生入口只用主键判定是否必须走委外规则，后续读取仍需组织及权限核验。 */
	public boolean containsTask(Long taskId) {
		if (taskId == null || !installed()) {
			return false;
		}
		return Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT EXISTS (SELECT 1 FROM mom_qms.qms_outsource_inspection_517 WHERE task_id = ?)",
				Boolean.class, taskId));
	}

	/** 分页时只需为已有委外任务的当前组织核验实名工厂授权。 */
	public boolean containsScope(long tenantId, String factory) {
		return Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT EXISTS (SELECT 1 FROM mom_qms.qms_outsource_inspection_517 WHERE tenant_id = ? AND factory_code = ?)",
				Boolean.class, tenantId, factory));
	}

	/** 分页装配回读标签时，只在已鉴权的当前组织和本页任务主键中匹配。 */
	public Set<Long> pageTasks(long tenantId, String factory, Collection<Long> taskIds) {
		if (taskIds.isEmpty()) {
			return Set.of();
		}
		return Set.copyOf(jdbc.queryForList("""
				SELECT task_id FROM mom_qms.qms_outsource_inspection_517
				 WHERE tenant_id = ? AND factory_code = ? AND task_id IN (%s)
				""".formatted(placeholders(taskIds)), Long.class, params(tenantId, factory, taskIds)));
	}

	/** 发给跨域调用方的永久回执只匹配当前工厂的实际原仓及请求的流水。 */
	public List<Proof> proofs(long tenantId, String factory, String warehouse, Collection<Long> flowIds) {
		if (flowIds.isEmpty()) {
			return List.of();
		}
		List<Object> values = new ArrayList<>();
		values.add(tenantId);
		values.add(factory);
		values.add(warehouse);
		values.addAll(flowIds);
		return jdbc.query(SELECT + """
				 WHERE tenant_id = ? AND factory_code = ? AND warehouse_code = ? AND flow_id IN (%s) ORDER BY flow_id
				""".formatted(placeholders(flowIds)), ROW, values.toArray()).stream().map(Binding::proof).toList();
	}

	/**
	 * 在原来料任务事务中绑定 WMS 证明和原始报检参数，数值实收保持原精度与单位。
	 */
	public void insert(long taskId, InspectionSource source, String sourceJson, Long requestedStandardId,
			int samplePopulation, Integer requestedSampleCount) {
		int updated = jdbc.update("""
				INSERT INTO mom_qms.qms_outsource_inspection_517
				       (task_id, flow_id, tenant_id, factory_code, warehouse_code, order_id, stock_id,
				        material_code, unit, quantity, source_json, requested_standard_id, sample_population,
				        requested_sample_count)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?, ?)
				""", taskId, Long.valueOf(source.flowId()), Long.valueOf(source.tenantId()), source.factoryCode(),
				source.warehouseCode(), Long.valueOf(source.orderId()), Long.valueOf(source.stockId()),
				source.materialCode(), source.unit(), new BigDecimal(source.quantity()), sourceJson,
				requestedStandardId, samplePopulation, requestedSampleCount);
		if (updated != 1) {
			throw new CheckedException("委外实收质检来源保存失败");
		}
	}

	/**
	 * 在原任务已保存实际终判和履历后签发，沿原任务存储时间以免时区/精度不一致。
	 */
	public void decide(Binding binding, String decision, String actor) {
		int updated = jdbc.update("""
				UPDATE mom_qms.qms_outsource_inspection_517 proof
				   SET decision = ?, decided_by = ?, decided_at = task.latest_inspection_time
				  FROM mom_qms.qms_inspection_purchase_task task
				 WHERE proof.task_id = ?
				   AND proof.tenant_id = ? AND proof.factory_code = ? AND proof.decision IS NULL
				   AND task.id = proof.task_id AND task.tenant_id = proof.tenant_id
				   AND task.factory_code = proof.factory_code
				""", decision, actor, binding.taskId(), binding.tenantId(), binding.factoryCode());
		if (updated != 1) {
			throw new CheckedException("委外实收质检终判保存失败");
		}
	}

	private static String placeholders(Collection<Long> keys) {
		return String.join(", ", Collections.nCopies(keys.size(), "?"));
	}

	private static Object[] params(long tenantId, String factory, Collection<Long> keys) {
		List<Object> values = new ArrayList<>();
		values.add(tenantId);
		values.add(factory);
		values.addAll(keys);
		return values.toArray();
	}

	/**
	 * @param taskId 原来料质检任务
	 * @param flowId WMS 原实收流水
	 * @param tenantId 实收与任务共同所属租户
	 * @param factoryCode 实收与任务共同所属工厂
	 * @param warehouseCode 冻结的实收原仓
	 * @param orderId WMS 原委外申请
	 * @param stockId 实收产生的唯一库存
	 * @param quantity 实收原量，按原库存固有单位
	 * @param unit 实收原单位
	 * @param sourceJson 登记时按 WMS 回执冻结的原件
	 * @param requestedStandardId 首次登记时明确请求的标准，允许自动选用
	 * @param samplePopulation 抽样总体的样本单位数
	 * @param requestedSampleCount 首次登记请求的取样数，可空
	 * @param decision 合格或不合格终判证据，检测中为空
	 * @param decidedAt 原来料任务签发时间，检测中为空
	 */
	public record Binding(long taskId, long flowId, long tenantId, String factoryCode, String warehouseCode,
			long orderId, long stockId, BigDecimal quantity, String unit, String sourceJson, Long requestedStandardId,
			int samplePopulation, Integer requestedSampleCount, String decision, LocalDateTime decidedAt) {

		/** 将冻结事实转换为精确文本身份、数量与终判时间。 */
		public Proof proof() {
			String status = decision == null ? "INSPECTING" : decision;
			String time = decidedAt == null ? null : decidedAt.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
			return new Proof(Long.toString(tenantId), factoryCode, warehouseCode, Long.toString(flowId),
					Long.toString(orderId), Long.toString(stockId), Long.toString(taskId), status,
					quantity.toPlainString(), unit, time);
		}
	}
}
