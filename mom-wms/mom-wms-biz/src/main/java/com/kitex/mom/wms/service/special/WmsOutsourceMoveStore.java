package com.kitex.mom.wms.service.special;

import cn.hutool.core.util.IdUtil;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.InspectionSource;
import com.kitex.mom.wms.dto.WmsOutsourceMoveDTO.Proof;
import com.kitex.mom.wms.service.special.WmsSpecialAccess.Scope;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static com.kitex.mom.wms.service.special.WmsSpecialRules.id;
import static com.kitex.mom.wms.service.special.WmsSpecialRules.number;
import static com.kitex.mom.wms.service.special.WmsSpecialRules.require;

/** 沿正式原件和原物理单据查询第 518 节移动账，登记写入与仓库过账共用事务。 */
@Repository
@RequiredArgsConstructor
class WmsOutsourceMoveStore {

	private static final String SOURCE = """
			SELECT r.*, o.mes_operation_id, o.mes_task_id, o.aps_operation_id, o.operation_code, o.task_code,
				o.source_route_node_code, o.planned_qty, f.stock_in_time, f.mat_valid_end_date,
				r.quantity - coalesce((SELECT sum(m.quantity) FROM mom_wms.wms_outsource_move_518 m
					WHERE m.source_flow_id = r.flow_id AND m.out_flow_id IS NOT NULL), 0) AS remaining
			FROM mom_wms.wms_outsource_receipt_517 r
			JOIN mom_wms.wms_mes_outsource_origin_516 o
				ON (o.wms_order_id, o.tenant_id, o.factory_code, o.warehouse_code)
				= (r.order_id, r.tenant_id, r.factory_code, r.warehouse_code)
			JOIN mom_wms.wms_inout_flow f ON f.id = r.flow_id
			WHERE r.tenant_id = ? AND r.factory_code = ? AND r.warehouse_code = ? AND r.order_id = ?
			""";

	private static final String POSTED = """
			SELECT m.*, r.material_code, r.material_name, r.unit, r.batch_no, r.barcode, r.serial_managed,
				r.produced_at, o.mes_operation_id, o.mes_task_id, o.operation_code, o.task_code,
				o.source_route_node_code, b.out_time, f.mat_valid_end_date,
				(b.id IS NOT NULL AND f.id IS NOT NULL AND b.state = '2' AND b.del_flag = '0'
					AND b.out_time IS NOT NULL AND b.bill_type = 'other_outsource' AND b.reviewer = m.operator
					AND (b.tenant_id, b.factory_code, b.warehouse_code, b.bill_no)
						= (m.tenant_id, m.factory_code, m.warehouse_code, m.out_bill_no)
					AND (f.tenant_id, f.factory_code, f.warehouse_code, f.bill_id, f.bill_no, f.bill_type)
						= (m.tenant_id, m.factory_code, m.warehouse_code, m.out_bill_id, m.out_bill_no, b.bill_type)
					AND f.operate_type = 'out' AND f.del_flag = '0' AND f.stock_proof_type = 'OUTBOUND'
					AND f.source_stock_id = m.stock_id AND f.source_flow_id = m.source_flow_id
					AND f.quality_source_type = 'QMS_OUTSOURCE_DISPOSITION' AND f.quality_source_id = m.id::text
					AND f.quality_task_id = m.qms_task_id AND f.quality_hold_no IS NULL
					AND f.quality_status = CASE m.kind WHEN 'MES_HANDOVER' THEN 'QUALIFIED' ELSE 'REJECTED' END
					AND f.quality_result = f.quality_status AND f.mat_num::text::numeric = m.quantity) AS valid
			FROM mom_wms.wms_outsource_move_518 m
			JOIN mom_wms.wms_outsource_receipt_517 r ON r.flow_id = m.source_flow_id
			JOIN mom_wms.wms_mes_outsource_origin_516 o ON o.wms_order_id = m.order_id
			LEFT JOIN mom_wms.wms_out_bill b ON b.id = m.out_bill_id
			LEFT JOIN mom_wms.wms_inout_flow f ON f.id = m.out_flow_id
			WHERE m.tenant_id = ? AND m.out_flow_id IS NOT NULL
			""";

	private final JdbcTemplate db;

	/**
	 * @param receipt 第 517 节已经按原生入库流水冻结的实物、组织和精确数量
	 * @param mesOperationId 第 516 节真实下达的 MES 工序任务主键
	 * @param mesTaskId 第 516 节实际生产工单主键
	 * @param apsOperationId 原 APS 委外工序主键
	 * @param operationCode 原 MES 工序任务号
	 * @param taskCode 原 MES 生产工单号
	 * @param routeNodeCode 冻结路线节点
	 * @param plannedQuantity 冻结委外交付计划量，使用和原入库相同的单位
	 * @param remaining 原入库扣除已完成实发及实退的理论余量
	 * @param stockInTime 原件首次物理入库时间
	 * @param expiresAt 原件有效期终止日期，可空
	 */
	record Source(InspectionSource receipt, String mesOperationId, String mesTaskId, String apsOperationId,
			String operationCode, String taskCode, String routeNodeCode, BigDecimal plannedQuantity, BigDecimal remaining,
			LocalDateTime stockInTime, LocalDate expiresAt) {
	}

	/**
	 * @param id 本事务预登记的受控出库主键
	 * @param source 已选原仓实收来源
	 * @param kind 本次去向 MES_HANDOVER 或 SUPPLIER_RETURN
	 * @param requestId 当前仓管人员实际请求号
	 * @param qmsTaskId 同笔已签发的 QMS 来料检验任务主键
	 * @param before 入账前实际库存量，使用原件基本单位
	 * @param quantity 本次精确扣减量，使用原件基本单位
	 */
	record Staged(long id, Source source, String kind, String requestId, long qmsTaskId, BigDecimal before,
			BigDecimal quantity) {
	}

	/**
	 * @param proof 已关联原生出库单据与流水的完整移动回执
	 * @param before 该原请求提交时核对的实际库存余额，使用原件基本单位
	 * @param scannedCode 当时录入或扫描的实际编码
	 * @param reason 当时登记的实物作业说明
	 * @param evidence 当时登记的作业凭证
	 */
	record Posted(Proof proof, BigDecimal before, String scannedCode, String reason, String evidence) {
	}

	/** 允许历史特殊收发启动，专用移交流程在 §518 实际启用以后才能办理。 */
	void requireReady() {
		boolean exists = Boolean.TRUE.equals(db.queryForObject("""
				SELECT pg_catalog.to_regprocedure('mom_wms.wms_outsource_move_ready_518()') IS NOT NULL
				""", Boolean.class));
		require(exists && Boolean.TRUE.equals(db.queryForObject(
				"SELECT mom_wms.wms_outsource_move_ready_518()", Boolean.class)),
				"委外原件实物作业尚未就绪，请核对V4第518节");
	}

	/** 按实际仓库及原申请列出全部受保护实收，包含已足量出库的历史。 */
	List<Source> sources(Scope scope, String orderId) {
		return db.query(SOURCE + " ORDER BY r.flow_id", this::source, scope.tenant(), scope.factory(),
				scope.warehouse(), id(orderId));
	}

	/** 在原仓事务内按精确主键核对一笔受保护实收，找不到时由业务调用方拒绝。 */
	Source source(Scope scope, String orderId, String flowId) {
		var rows = db.query(SOURCE + " AND r.flow_id = ?", this::source, scope.tenant(), scope.factory(),
				scope.warehouse(), id(orderId), id(flowId));
		return rows.isEmpty() ? null : rows.get(0);
	}

	private Source source(ResultSet row, int rowNum) throws SQLException {
		var receipt = new InspectionSource(row.getString("tenant_id"), row.getString("factory_code"),
				row.getString("warehouse_code"), row.getString("order_id"), row.getString("operation_id"),
				row.getString("flow_id"), row.getString("stock_id"), row.getString("bill_id"), row.getString("bill_no"),
				row.getString("bill_detail_id"), row.getString("material_code"), row.getString("material_name"),
				row.getString("unit"), number(row.getBigDecimal("quantity")), row.getString("batch_no"),
				row.getString("barcode"), row.getBoolean("serial_managed"), row.getString("supplier_code"),
				row.getString("produced_at"));
		return new Source(receipt, row.getString("mes_operation_id"), row.getString("mes_task_id"),
				row.getString("aps_operation_id"),
				row.getString("operation_code"), row.getString("task_code"), row.getString("source_route_node_code"),
				row.getBigDecimal("planned_qty"), row.getBigDecimal("remaining"),
				row.getObject("stock_in_time", LocalDateTime.class), row.getObject("mat_valid_end_date", LocalDate.class));
	}

	/**
	 * 库存尚未扣减前登记签发、请求及原件依据。原仓和原库存锁须由调用方持有，
	 * 数据库用该同事务登记行授权唯一的原件扣减和出库流水。
	 */
	Staged stage(Scope scope, Source source, String kind, String requestId, long qmsTask, BigDecimal before,
			BigDecimal amount, String scannedCode, String reason, String evidence) {
		long moveId = IdUtil.getSnowflakeNextId();
		var receipt = source.receipt();
		require(db.update("""
				INSERT INTO mom_wms.wms_outsource_move_518 (
					id, tenant_id, factory_code, warehouse_code, order_id, source_flow_id, stock_id, kind, request_id,
					operator, qms_task_id, before_qty, quantity, scanned_code, reason, evidence
				) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
				""", moveId, scope.tenant(), scope.factory(), scope.warehouse(), id(receipt.orderId()),
				id(receipt.flowId()), id(receipt.stockId()), kind, requestId, scope.operator(), qmsTask, before, amount,
				scannedCode, reason, evidence) == 1, "委外原件实物移动未能登记");
		return new Staged(moveId, source, kind, requestId, qmsTask, before, amount);
	}

	/**
	 * 仅第一次关联本事务的实际出库流水。
	 * 实际出库的质量、来源、单据及数量对不上时整笔回滚。
	 */
	Proof finish(Scope scope, Staged movement, long billId, String billNo) {
		require(db.update("""
				UPDATE mom_wms.wms_outsource_move_518 m
				SET out_bill_id = ?, out_bill_no = ?, out_flow_id = (
					SELECT f.id FROM mom_wms.wms_inout_flow f
					WHERE f.tenant_id = m.tenant_id AND f.factory_code = m.factory_code AND f.warehouse_code = m.warehouse_code
						AND f.operate_type = 'out' AND f.bill_id = ? AND f.bill_no = ? AND f.del_flag = '0'
						AND f.source_flow_id = m.source_flow_id AND f.source_stock_id = m.stock_id
						AND f.quality_source_type = 'QMS_OUTSOURCE_DISPOSITION' AND f.quality_source_id = m.id::text
				)
				WHERE m.id = ? AND m.tenant_id = ? AND m.factory_code = ? AND m.warehouse_code = ?
					AND m.out_bill_id IS NULL AND m.out_flow_id IS NULL AND m.out_bill_no IS NULL
				""", billId, billNo, billId, billNo, movement.id(), scope.tenant(), scope.factory(), scope.warehouse()) == 1,
				"实际委外出库单据及流水关联失败");
		var posted = posted(scope.tenant(), scope.factory(), movement.id());
		require(posted != null, "未回读到实际委外出库流水，整笔操作已回滚");
		return posted.proof();
	}

	/** 按租户回读原号，原操作人与工厂、仓库及明细须全部一致后才能返回回执。 */
	Posted request(Scope scope, String requestId) {
		var rows = db.query(POSTED + " AND m.kind = 'MES_HANDOVER' AND m.request_id = ?", this::posted,
				scope.tenant(), requestId);
		return rows.isEmpty() ? null : rows.get(0);
	}

	/** 带原操作实际身份核对本厂原工序的已过账凭证，另由调用方逐个核原仓授权。 */
	List<Proof> byOperation(Long tenant, String factory, long operationId) {
		return db.query(POSTED + " AND m.factory_code = ? AND o.mes_operation_id = ? ORDER BY b.out_time, m.id",
				this::posted, tenant, factory, operationId).stream().map(Posted::proof).toList();
	}

	/** 精确读取本厂已过账移动。实际仓库权限必须在返回前由调用方核对。 */
	Posted posted(Long tenant, String factory, long moveId) {
		var rows = db.query(POSTED + " AND m.factory_code = ? AND m.id = ?", this::posted, tenant, factory, moveId);
		return rows.isEmpty() ? null : rows.get(0);
	}

	private Posted posted(ResultSet r, int rowNum) throws SQLException {
		require(r.getBoolean("valid"), "委外实物移动与原出库凭证不一致");
		var proof = new Proof(r.getString("id"), r.getString("request_id"), r.getString("kind"),
				r.getString("tenant_id"), r.getString("factory_code"), r.getString("warehouse_code"),
				r.getString("order_id"), r.getString("source_flow_id"), r.getString("stock_id"),
				r.getString("mes_task_id"), r.getString("mes_operation_id"), r.getString("operation_code"),
				r.getString("task_code"), r.getString("source_route_node_code"), r.getString("material_code"),
				r.getString("material_name"), r.getString("unit"), number(r.getBigDecimal("quantity")),
				r.getString("batch_no"), r.getString("barcode"), r.getBoolean("serial_managed"),
				r.getString("qms_task_id"), r.getString("out_bill_id"), r.getString("out_bill_no"),
				r.getString("out_flow_id"), r.getString("operator"),
				r.getObject("out_time", LocalDateTime.class).toString(), r.getString("produced_at"),
				r.getString("mat_valid_end_date"));
		return new Posted(proof, r.getBigDecimal("before_qty"), r.getString("scanned_code"), r.getString("reason"),
				r.getString("evidence"));
	}
}
