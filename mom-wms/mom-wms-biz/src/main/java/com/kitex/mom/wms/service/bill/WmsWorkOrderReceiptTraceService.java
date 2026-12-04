package com.kitex.mom.wms.service.bill;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.dto.MesReceiptReversalBasis;
import com.kitex.mom.wms.dto.WmsWorkOrderReceiptAttainment;
import com.kitex.mom.wms.dto.WmsWorkOrderReceiptTrace;
import com.kitex.mom.wms.dto.WmsWorkOrderReceiptTrace.BarcodeReceipt;
import com.kitex.mom.wms.dto.WmsWorkOrderReceiptTrace.Bill;
import com.kitex.mom.wms.dto.WmsWorkOrderReceiptTrace.ContainerReceipt;
import com.kitex.mom.wms.dto.WmsWorkOrderReceiptTrace.Movement;
import com.kitex.mom.wms.dto.WmsWorkOrderReceiptTrace.Notice;
import com.kitex.mom.wms.dto.WmsWorkOrderReceiptTrace.ReportSources;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/** 从 WMS 原通知、入库单、库存流水及已执行红冲单复核生产工单实收，一次查询共用只读快照。 */
@Service
@RequiredArgsConstructor
public class WmsWorkOrderReceiptTraceService {

	private static final int PAGE_SIZE = 20;
	private static final int MAX_ATTAINMENT_ORIGINS = 200;
	private static final String ATTAINMENT_GAP = "当前范围内的成品收货依据未能完整核对";
	private static final String NOTICE_COLUMNS = """
			SELECT n.id,n.state,n.warehouse_code,n.source_request_id,
			       COALESCE(n.mes_request_fingerprint,n.source_request_fingerprint) AS receipt_fingerprint,
			       n.notice_in_num,n.all_in_num,n.all_not_in_num,n.finished_goods_reversed_num
			""";
	private static final String NOTICES = """
			 FROM mom_wms.wms_in_notice n
			 WHERE n.tenant_id=:tenant AND n.factory_code=:factory AND n.del_flag='0'
			   AND n.document_table='mes_task' AND n.document_id=:task AND n.bill_type='product'
			""";
	private static final String VISIBLE_NOTICES = NOTICES + " AND n.warehouse_code IN (:warehouses) ";
	private static final String BILLS = """
			 FROM mom_wms.wms_in_bill b
			 WHERE b.tenant_id=:tenant AND b.factory_code=:factory AND b.del_flag='0'
			   AND b.warehouse_code=:warehouse AND b.bill_type='product' AND b.notice_id=:notice
			""";
	private static final String TRANSFORM_RECEIPT = "mom_wms.wms_physical_transform_receipt";
	private static final String TRANSFORM_SPLIT_RECEIPT = "mom_wms.wms_transform_split_receipt_531";
	private static final List<String> TRANSFORM_SOURCES = List.of("mom_mes.mes_physical_transform_handover",
			"mom_mes.mes_task", "mom_mes.mes_warehouse_live_stock", "mom_mes.mes_produce_task", "mom_mes.mes_task_report");
	private static final String TRANSFORM_RECEIPT_SCOPE = """
			JOIN mom_mes.mes_physical_transform_handover h
			  ON (h.id,h.tenant_id,h.factory_code,h.stock_id)=(s.hold_id,s.tenant_id,s.factory_code,s.stock_id)
			JOIN mom_mes.mes_task t
			  ON (t.id,t.tenant_id,t.factory_code)=(:task,s.tenant_id,s.factory_code)
			WHERE s.tenant_id=:tenant AND s.factory_code=:factory
			  AND (
			    EXISTS (
			      SELECT 1 FROM mom_mes.mes_warehouse_live_stock l
			      JOIN mom_mes.mes_produce_task p
			        ON (p.tenant_id,p.factory_code,p.code,p.task_code)=(l.tenant_id,l.factory_code,l.produce_task_code,t.code)
			      WHERE (l.id,l.tenant_id,l.factory_code)=(h.stock_id,s.tenant_id,s.factory_code)
			    )
			    OR EXISTS (
			      SELECT 1 FROM mom_mes.mes_task_report r
			      WHERE (r.tenant_id,r.factory_code,r.task_code)=(t.tenant_id,t.factory_code,t.code)
			        AND EXISTS (
			          SELECT 1
			          FROM jsonb_array_elements(CASE WHEN jsonb_typeof(h.origin->'shares')='array'
			               THEN h.origin->'shares' ELSE '[]'::jsonb END) share
			          WHERE share->>'sourceReportId'=r.id::text
			        )
			    )
			  )
			""";

	private final NamedParameterJdbcTemplate db;
	private final WmsInBillAccess access;
	private final WmsFinishedGoodsWritebackReader writebacks;
	private final WmsOutsourceReceiptAttainmentReader outsourceReceipts;
	private final WmsTransformReceiptAttainmentReader transformReceipts;

	/**
	 * 以实际工单主键查一张可见通知。分批、多仓独立列账，合批实收只属于原工单。
	 * 二次翻流水页时须核原通知，避免刷新期间将另一张通知的流水续接到上一次结果。
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public WmsWorkOrderReceiptTrace read(Long taskId, String expectedFactory, int noticePage,
			int movementPage, Long expectedNoticeId) {
		return read(taskId, expectedFactory, noticePage, movementPage, expectedNoticeId, null);
	}

	/** 仓库原通知入口传 noticeId，仅核这一张。工单入口不传，仍在所有授权仓的通知中分页。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public WmsWorkOrderReceiptTrace read(Long taskId, String expectedFactory, int noticePage,
			int movementPage, Long expectedNoticeId, Long noticeId) {
		return read(access.receiptReadScope(), taskId, expectedFactory, noticePage, movementPage, expectedNoticeId, noticeId, null, null);
	}

	/**
	 * 在一次只读快照内核对原工单的标准成品通知、委外末序及转换实收。授权或证据不全时保留待核。
	 * @param taskId 原 MES 工单主键
	 * @param expectedFactory 发起追溯的正式发布单所在工厂，必须与实际授权工厂一致
	 * @return 已授权的原收货及红冲，整组缺少授权或凭证时返回通用缺口
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public WmsWorkOrderReceiptAttainment attainment(Long taskId, String expectedFactory) {
		var scope = access.receiptReadScope();
		if (!Objects.equals(scope.factory(), expectedFactory) || taskId == null || taskId <= 0) {
			throw new CheckedException("请从当前工厂的原工单重新打开成品入库达成");
		}
		var params = new MapSqlParameterSource("tenant", scope.tenant()).addValue("factory", scope.factory())
				.addValue("task", taskId).addValue("limit", MAX_ATTAINMENT_ORIGINS + 1);
		String observedAt = Objects.requireNonNull(db.queryForObject("SELECT transaction_timestamp()",
				params, OffsetDateTime.class)).toInstant().toString();
		var originals = db.query(NOTICE_COLUMNS + """
				, n.mes_void_actor IS NOT NULL AND n.mes_void_time IS NOT NULL AS recorded_void
				""" + NOTICES + " ORDER BY n.id LIMIT :limit", params,
				(row, index) -> new AttainmentOrigin(original(row, index), row.getBoolean("recorded_void")));
		if (originals.size() > MAX_ATTAINMENT_ORIGINS) {
			return new WmsWorkOrderReceiptAttainment(scope.tenant().toString(), scope.factory(), taskId.toString(),
					observedAt, List.of(), ATTAINMENT_GAP);
		}
		var actualWarehouses = originals.stream().map(entry -> entry.notice().warehouse()).filter(Objects::nonNull)
				.distinct().toList();
		var readable = access.readableProductWarehouses(scope, actualWarehouses);
		var notices = new ArrayList<WmsWorkOrderReceiptAttainment.Notice>();
		var outsourced = outsourceReceipts.read(scope, taskId, MAX_ATTAINMENT_ORIGINS - originals.size());
		var transformed = transformReceipts.read(scope, taskId,
				MAX_ATTAINMENT_ORIGINS - originals.size() - outsourced.receipts().size());
		boolean transformationsComplete = transformed.available() ? transformed.complete() : !transformReceiptGap(params);
		boolean complete = outsourced.complete() && transformationsComplete;
		for (var entry : originals) {
			var notice = entry.notice();
			if (notice.warehouse() == null || !readable.contains(notice.warehouse())) {
				complete = false;
				continue;
			}
			params.addValue("notice", notice.id()).addValue("warehouse", notice.warehouse());
			var postingScope = readablePostingWarehouses(scope, params, notice.warehouse());
			var product = readProduct(params);
			WmsPosting posting;
			if (!postingScope.complete()) {
				// 不通过单张通知的反向数量透露其他仓库的实物事实。
				posting = WmsPosting.unverified(ATTAINMENT_GAP);
			} else if (!entry.hasKnownState()) {
				posting = WmsPosting.unverified("原通知状态或未收货作废凭证待核");
			} else {
				posting = readPosting(params, notice, product, postingScope, null, null, false);
			}
			complete &= posting.gap() == null;
			notices.add(new WmsWorkOrderReceiptAttainment.Notice(notice.id().toString(), notice.request(),
					product.material(), product.unit(), decimal(notice.requested()), decimal(posting.received()),
					decimal(posting.reversed()), decimal(posting.net()), posting.gap(), reversalBasis(params, posting)));
		}
		return new WmsWorkOrderReceiptAttainment(scope.tenant().toString(), scope.factory(), taskId.toString(),
				observedAt, List.copyOf(notices), complete ? null : ATTAINMENT_GAP, outsourced.receipts(), transformed.receipts());
	}

	/** 已核实的反向流水与出件在同一仓库快照关联。投递状态滞后时仍使用已冻结的原事件。 */
	private String reversalBasis(MapSqlParameterSource params, WmsPosting posting) {
		BigDecimal reversed = posting.reversed();
		if (reversed == null || reversed.signum() <= 0) {
			return null;
		}
		params.addValue("eventLimit", MesReceiptReversalBasis.MAX_EVENTS + 1);
		var events = db.query("""
				SELECT c.id, o.event_id, o.fingerprint, c.total_quantity
				FROM mom_wms.wms_finished_goods_receipt_correction c
				LEFT JOIN mom_wms.wms_finished_goods_receipt_reverse_outbox o ON o.correction_id=c.id
				  AND o.tenant_id=c.tenant_id AND o.factory_code=c.factory_code AND o.notice_id=c.notice_id
				  AND o.source_mes_inbound_request_id=c.source_mes_inbound_request_id AND o.del_flag='0'
				WHERE c.tenant_id=:tenant AND c.factory_code=:factory AND c.notice_id=:notice
				  AND c.source_mes_inbound_request_id=:request AND c.source_request_fingerprint=:fingerprint
				  AND c.status='EXECUTED' AND c.executed_time IS NOT NULL AND c.del_flag='0'
				LIMIT :eventLimit
				""", params, (row, index) -> new MesReceiptReversalBasis.Event(row.getObject("id", Long.class),
				row.getString("event_id"), row.getString("fingerprint"), row.getBigDecimal("total_quantity")));
		return MesReceiptReversalBasis.fingerprint(events, reversed);
	}

	/**
	 * 实物转换可能包含多个工单的投入。匹配原工单时保留待核，直到能按实际过账原件归属各来源。
	 */
	private boolean transformReceiptGap(MapSqlParameterSource params) {
		var relations = new ArrayList<>(List.of(TRANSFORM_RECEIPT, TRANSFORM_SPLIT_RECEIPT));
		relations.addAll(TRANSFORM_SOURCES);
		var ledgers = db.query("""
				SELECT relation,
				       CASE WHEN ledger IS NULL THEN 'ABSENT'
				            WHEN pg_catalog.has_schema_privilege(split_part(relation, '.', 1), 'USAGE')
				             AND pg_catalog.has_table_privilege(ledger, 'SELECT') THEN 'READY'
				            ELSE 'RESTRICTED' END AS access_state
				FROM unnest(ARRAY[:relations]::text[]) AS names(relation)
				CROSS JOIN LATERAL (SELECT pg_catalog.to_regclass(relation) AS ledger) catalog
				""", new MapSqlParameterSource("relations", relations),
				(row, index) -> Map.entry(row.getString("relation"), row.getString("access_state")))
				.stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
		for (String relation : List.of(TRANSFORM_RECEIPT, TRANSFORM_SPLIT_RECEIPT)) {
			if (transformReceiptGap(params, ledgers, relation)) {
				return true;
			}
		}
		return false;
	}

	/** 只有本节已安装的事实源才参与。缺读取权时保留待核，SQL 表名仅取固定目录。 */
	private boolean transformReceiptGap(MapSqlParameterSource params, Map<String, String> ledgers, String relation) {
		String access = ledgers.get(relation);
		if ("ABSENT".equals(access)) {
			return false;
		}
		if (!"READY".equals(access)) {
			return true;
		}
		if (TRANSFORM_SOURCES.stream().anyMatch(source -> !"READY".equals(ledgers.get(source)))) {
			return true;
		}
		return Boolean.TRUE.equals(db.queryForObject(
				"SELECT EXISTS (SELECT 1 FROM " + relation + " s " + TRANSFORM_RECEIPT_SCOPE + ")", params, Boolean.class));
	}

	/**
	 * 报工入口按 MES 永久申请号及指纹定位唯一原通知。只在实际工单内查找，
	 * 老协议和新协议若同号并存则待核，随后仍由原仓库权限决定能否查看流水。
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public WmsWorkOrderReceiptTrace readRequest(Long taskId, String factory, String request, String fingerprint,
			int movementPage, Long expectedNoticeId) {
		return readRequest(taskId, factory, request, fingerprint, movementPage, expectedNoticeId, null);
	}

	/** 从生产箱单按同一入库原申请查指定容器。整张通知分页，容器汇总覆盖该通知全部已过账流水。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public WmsWorkOrderReceiptTrace readRequest(Long taskId, String factory, String request, String fingerprint,
			int movementPage, Long expectedNoticeId, String containerCode) {
		return readRequest(taskId, factory, request, fingerprint, movementPage, expectedNoticeId, containerCode, null);
	}

	/** 按原申请核对整张通知、指定容器和实物条码；同码实收按仓库原流水归集，跨页仍取全量。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public WmsWorkOrderReceiptTrace readRequest(Long taskId, String factory, String request, String fingerprint,
			int movementPage, Long expectedNoticeId, String containerCode, String barcode) {
		if (barcode != null && (barcode.isBlank() || barcode.length() > 500)) {
			throw new CheckedException("请从原报工选择完整实物条码");
		}
		var scope = access.receiptReadScope();
		if (containerCode != null && (containerCode.isBlank() || containerCode.length() > 100)) {
			throw new CheckedException("请从原生产箱单选择完整箱码");
		}
		if (!Objects.equals(scope.factory(), factory) || taskId == null || taskId <= 0 || request == null
				|| request.isBlank() || request.length() > 64 || fingerprint == null || !fingerprint.matches("[a-fA-F0-9]{64}")) {
			throw new CheckedException("请从原报工的成品入库申请重新打开通知");
		}
		var params = new MapSqlParameterSource("tenant", scope.tenant()).addValue("factory", factory)
				.addValue("task", taskId).addValue("legacy", "MES_TASK_IN_WMS:" + request)
				.addValue("current", "MES_TASK_IN_WMS_V2:" + request);
		var candidates = db.query("SELECT n.id,COALESCE(n.mes_request_fingerprint,n.source_request_fingerprint) AS receipt_fingerprint" + NOTICES
				+ " AND n.source_request_id IN (:legacy,:current) LIMIT 2", params,
				(rs, i) -> new RequestNotice(rs.getLong("id"), rs.getString("receipt_fingerprint")));
		if (candidates.size() != 1 || !fingerprint.equals(candidates.get(0).fingerprint())) {
			throw new CheckedException("当前工单及原申请未能唯一核对到仓库通知");
		}
		return read(scope, taskId, factory, 1, movementPage, expectedNoticeId, candidates.get(0).id(), containerCode, barcode);
	}

	private record RequestNotice(long id, String fingerprint) {}

	private WmsWorkOrderReceiptTrace read(WmsInBillAccess.Scope scope, Long taskId, String expectedFactory, int noticePage,
			int movementPage, Long expectedNoticeId, Long noticeId, String containerCode, String barcode) {
		if (!Objects.equals(scope.factory(), expectedFactory) || taskId == null || taskId <= 0
				|| noticePage < 1 || movementPage < 1 || (movementPage > 1 && expectedNoticeId == null)
				|| (noticeId != null && (noticeId <= 0 || noticePage != 1))) {
			throw new CheckedException("请从当前工厂的原工单重新打开收货记录");
		}
		var params = new MapSqlParameterSource().addValue("tenant", scope.tenant())
				.addValue("factory", scope.factory()).addValue("task", taskId);
		String selected = noticeId == null ? "" : " AND n.id=:selectedNotice ";
		params.addValue("selectedNotice", noticeId, Types.BIGINT);
		var actualWarehouses = db.queryForList("SELECT DISTINCT n.warehouse_code" + NOTICES + selected, params, String.class);
		var warehouses = access.readableProductWarehouses(scope, actualWarehouses);
		params.addValue("warehouses", warehouses).addValue("offset", noticePage - 1L);
		String visible = VISIBLE_NOTICES + selected;
		long count = warehouses.isEmpty() ? 0 : db.queryForObject("SELECT count(*)" + visible, params, Long.class);
		if (noticeId != null && count == 0) {
			throw new CheckedException("当前工单及授权仓下未查到原通知");
		}
		if (count == 0 && noticePage == 1 && expectedNoticeId == null) {
			return new WmsWorkOrderReceiptTrace(scope.tenant().toString(), scope.factory(), taskId.toString(),
					0, null, List.of(), 0, List.of(), Map.of(), null, null);
		}
		if (noticePage > count) {
			throw new CheckedException("可查看的通知已变化，请刷新工单收货记录");
		}
		var notice = db.queryForObject(NOTICE_COLUMNS + visible + " ORDER BY n.id LIMIT 1 OFFSET :offset", params, this::original);
		if (expectedNoticeId != null && !expectedNoticeId.equals(notice.id())) {
			throw new CheckedException("原通知已变化，请从第一页重新核对");
		}
		params.addValue("notice", notice.id()).addValue("warehouse", notice.warehouse());
		Product product = readProduct(params);
		var posting = readPosting(params, notice, product, readablePostingWarehouses(scope, params, notice.warehouse()),
				containerCode, barcode, true);
		var totals = posting.totals();
		long offset = (movementPage - 1L) * PAGE_SIZE;
		if (movementPage > 1 && offset >= totals.count()) {
			throw new CheckedException("收货流水页已变化，请重新核对原通知");
		}
		List<Movement> movements = movements(params, offset);
		var correctionNumbers = movements.stream().filter(Movement::verified).map(Movement::correctionNo)
				.filter(Objects::nonNull).distinct().toList();
		String gap = posting.gap();
		BigDecimal net = posting.net();
		var result = new Notice(notice.id().toString(), notice.warehouse(), notice.request(), notice.state(),
				product.material(), product.unit(), decimal(notice.requested()), decimal(posting.received()),
				gap == null ? decimal(notice.requested().subtract(totals.received())) : null,
				decimal(posting.reversed()),
				decimal(net), gap, readReportSources(params, notice, product, net), decimal(notice.registered()),
				gap == null ? decimal(posting.bills().awaitingPosting()) : null, gap == null ? decimal(notice.unregistered()) : null);
		return new WmsWorkOrderReceiptTrace(scope.tenant().toString(), scope.factory(), taskId.toString(), count,
				result, posting.bills().entries(), totals.count(), movements, writebacks.read(scope.tenant(), scope.factory(),
					notice.warehouse(), taskId, notice.id(), correctionNumbers), totals.containerReceipt(containerCode, gap),
				totals.barcodeReceipt(barcode, gap));
	}

	private Original original(ResultSet row, int index) throws SQLException {
		return new Original(row.getLong("id"), row.getString("state"), row.getString("warehouse_code"),
				WmsReceiptReportSources.requestId(row.getString("source_request_id")), row.getString("receipt_fingerprint"),
				row.getBigDecimal("notice_in_num"), row.getBigDecimal("all_in_num"), row.getBigDecimal("all_not_in_num"),
				row.getBigDecimal("finished_goods_reversed_num"));
	}

	/** 单张原通知与工单达成共用同一实收、红冲、未过账与原证据核对。 */
	private WmsPosting readPosting(MapSqlParameterSource params, Original notice, Product product,
			PostingWarehouses warehouseScope, String containerCode, String barcode, boolean includeBills) {
		params.addValue("flowWarehouses", warehouseScope.readable())
				.addValue("validOrigin", notice.identifiable(), Types.BOOLEAN)
				.addValue("request", notice.request(), Types.VARCHAR).addValue("fingerprint", notice.fingerprint(), Types.VARCHAR)
				.addValue("material", product.material(), Types.VARCHAR).addValue("unit", product.unit(), Types.VARCHAR)
				.addValue("container", containerCode, Types.VARCHAR).addValue("barcode", barcode, Types.VARCHAR);
		var bills = readBillLedger(params, includeBills);
		var totals = totals(params);
		String gap = discrepancy(notice, product, totals, bills);
		if (gap == null && hasMissingPosting(params)) {
			gap = "已审核入库单或已执行红冲单缺少对应的实物流水";
		}
		return new WmsPosting(bills, totals, gap);
	}

	/**
	 * 建单即登记数量，Web 草稿、待审核单和 PDA 处理中单都尚未过账。
	 * 按入库明细逐行核物料、单位及原通知归属；明细空缺或未知状态不能按零登记解释。
	 */
	private BillLedger readBillLedger(MapSqlParameterSource params, boolean includeBills) {
		return db.query("""
				SELECT b.id,b.bill_no,b.state,
				       CASE WHEN count(d.id)>0 AND bool_and(coalesce(
				           nd.id IS NOT NULL AND nd.mat_code=:material AND nd.mat_unit=:unit
				           AND d.mat_code=nd.mat_code AND d.mat_unit=nd.mat_unit
				           AND d.mat_num>0 AND d.mat_num::text NOT IN ('NaN','Infinity','-Infinity'),false))
				         THEN sum(cast(d.mat_num AS numeric)) END AS quantity
				FROM mom_wms.wms_in_bill b
				LEFT JOIN mom_wms.wms_in_bill_detail d ON d.bill_id=b.id AND d.tenant_id=b.tenant_id
				  AND d.factory_code=b.factory_code AND d.warehouse_code=b.warehouse_code AND d.del_flag='0'
				LEFT JOIN mom_wms.wms_in_notice_detail nd ON nd.notice_id=b.notice_id AND nd.id=d.notice_detail_id
				  AND nd.tenant_id=b.tenant_id AND nd.factory_code=b.factory_code
				  AND nd.warehouse_code=b.warehouse_code AND nd.del_flag='0'
				WHERE b.tenant_id=:tenant AND b.factory_code=:factory AND b.del_flag='0'
				  AND b.warehouse_code=:warehouse AND b.bill_type='product' AND b.notice_id=:notice
				GROUP BY b.id,b.bill_no,b.state ORDER BY b.id
				""", params, rows -> {
			List<Bill> entries = new ArrayList<>();
			BigDecimal awaiting = BigDecimal.ZERO;
			boolean complete = true;
			while (rows.next()) {
				String state = rows.getString("state");
				BigDecimal quantity = rows.getBigDecimal("quantity");
				if (includeBills) {
					entries.add(new Bill(rows.getString("id"), rows.getString("bill_no"), state, decimal(quantity)));
				}
				if (state == null || quantity == null) {
					complete = false;
					continue;
				}
				switch (state) {
					case "0", "1", "11" -> awaiting = awaiting.add(quantity);
					case "2", "12" -> { /* 已过账单另逐行核对库存流水。 */ }
					default -> complete = false;
				}
			}
			return new BillLedger(List.copyOf(entries), complete ? awaiting : null);
		});
	}

	/** 原仓已按通知授权。红冲可能在移库后的仓库执行，另按冻结明细取得目标仓并逐仓核验查看权。 */
	private PostingWarehouses readablePostingWarehouses(WmsInBillAccess.Scope scope, MapSqlParameterSource params,
			String origin) {
		var destinations = db.queryForList("""
				SELECT DISTINCT d.warehouse_code
				FROM mom_wms.wms_finished_goods_receipt_correction c
				JOIN mom_wms.wms_finished_goods_receipt_correction_detail d ON d.correction_id=c.id
				  AND d.tenant_id=c.tenant_id AND d.factory_code=c.factory_code AND d.del_flag='0'
				WHERE c.notice_id=:notice AND c.tenant_id=:tenant AND c.factory_code=:factory
				  AND c.status='EXECUTED' AND c.del_flag='0' AND d.warehouse_code<>:warehouse
				""", params, String.class);
		if (destinations.isEmpty()) {
			return new PostingWarehouses(List.of(origin), true);
		}
		var visible = new ArrayList<>(access.readableProductWarehouses(scope, destinations));
		visible.add(origin);
		return new PostingWarehouses(visible, visible.size() == destinations.size() + 1);
	}

	/** 流水只读当前页，关联红冲案件在具备纠错查看权限时提供单号。 */
	private List<Movement> movements(MapSqlParameterSource params, long offset) {
		params.addValue("flowOffset", offset);
		boolean showCorrection = access.canReadCorrectionNumber();
		return db.query(MOVEMENTS + " ORDER BY f.id LIMIT " + PAGE_SIZE + " OFFSET :flowOffset", params,
				(row, index) -> new Movement(row.getString("id"), row.getString("bill_no"), row.getString("operate_type"),
						showCorrection && row.getBoolean("verified") ? row.getString("correction_no") : null,
						row.getString("source_flow_id"), row.getString("mat_code"),
						row.getString("mat_unit"), decimal(row.getBigDecimal("mat_num")), row.getString("mat_batch"),
						row.getString("mat_barcode"), row.getString("warehouse_code"), row.getString("site_code"),
						row.getBoolean("verified"), row.getBoolean("verified") ? row.getString("receipt_container") : null));
	}

	/** 通知或明细缺少编码、单位，或混有多产品/多单位时，不对其进行数量加减。 */
	private Product readProduct(MapSqlParameterSource params) {
		var rows = db.query("""
				SELECT DISTINCT d.mat_code,d.mat_unit FROM mom_wms.wms_in_notice_detail d
				WHERE d.tenant_id=:tenant AND d.factory_code=:factory AND d.warehouse_code=:warehouse
				  AND d.del_flag='0' AND d.notice_id=:notice LIMIT 2
				""", params, (row, index) -> new Product(row.getString("mat_code"), row.getString("mat_unit")));
		return rows.size() == 1 ? rows.get(0) : new Product(null, null);
	}

	/** MES 的成品申请协议将各笔报工冻结在一条通知明细。多行旧通知继续按实物流水核账。 */
	private ReportSources readReportSources(MapSqlParameterSource params, Original notice, Product product, BigDecimal net) {
		if (!notice.identifiable() || product.material() == null || product.material().isBlank()
				|| product.unit() == null || product.unit().isBlank()) {
			return WmsReceiptReportSources.unknown("原 MES 申请、物料或单位待核");
		}
		return db.query("""
				SELECT d.source_quality_evidence_snapshot, d.source_quality_evidence_fingerprint,
				       d.source_quality_task_ids, d.notice_in_num, count(*) OVER () AS detail_count
				FROM mom_wms.wms_in_notice_detail d
				WHERE d.tenant_id=:tenant AND d.factory_code=:factory AND d.warehouse_code=:warehouse
				  AND d.notice_id=:notice AND d.del_flag='0'
				ORDER BY d.id LIMIT 1
				""", params, rows -> {
			if (!rows.next() || rows.getLong("detail_count") != 1) {
				return WmsReceiptReportSources.unknown("原申请未能定位唯一成品通知明细");
			}
			return WmsReceiptReportSources.read(rows.getString("source_quality_evidence_snapshot"),
					rows.getString("source_quality_evidence_fingerprint"), rows.getString("source_quality_task_ids"),
					rows.getBigDecimal("notice_in_num"), notice.requested(), net);
		});
	}

	/**
	 * 原入库流水标识首次实收，红冲流水的库存主键标识批准扣减时的库存行；分拆或移库可生成新的主键。
	 * 按入库明细核批次及单件码，按审批冻结行核实扣数量与库位，双方均不依赖现存库存余额。
	 */
	private static final String MOVEMENTS = """
			SELECT f.id,b.bill_no,f.operate_type,c.correction_no,f.source_flow_id,f.mat_code,f.mat_unit,
			       f.mat_num,f.mat_batch,f.mat_barcode,f.warehouse_code,f.site_code,
			       CASE WHEN nullif(btrim(d.container_code),'') IS NOT NULL
			         AND d.container_code=CASE WHEN f.operate_type='in' THEN f.container_code ELSE p.container_code END
			         THEN d.container_code END AS receipt_container,
			       CASE WHEN cast(:validOrigin AS boolean) AND b.state IN ('2','12')
			         AND f.mat_num>0 AND f.source_mes_inbound_request_id=:request AND f.bill_type='product'
			         AND f.bill_id=f.source_in_bill_id AND f.bill_detail_id=f.source_in_bill_detail_id
			         AND f.source_stock_id IS NOT NULL AND d.id IS NOT NULL AND nd.id IS NOT NULL
			         AND d.mat_code=f.mat_code AND nd.mat_code=:material AND f.mat_code=:material
			         AND d.mat_unit=f.mat_unit AND nd.mat_unit=:unit AND f.mat_unit=:unit
			         AND nullif(d.mat_batch,'') IS NOT DISTINCT FROM nullif(f.mat_batch,'')
			         AND nullif(d.mat_barcode,'') IS NOT DISTINCT FROM nullif(f.mat_barcode,'')
			         AND count(*) FILTER (WHERE f.operate_type='in' AND f.stock_proof_type='MES_FINISHED_GOODS_RECEIPT')
			             OVER (PARTITION BY b.id,d.id)=1
			         AND ((f.stock_proof_type='MES_FINISHED_GOODS_RECEIPT' AND f.operate_type='in' AND f.mat_num=d.mat_num
			               AND d.site_code IS NOT DISTINCT FROM f.site_code)
			           OR (f.stock_proof_type='MES_FINISHED_GOODS_RECEIPT_REVERSAL' AND f.operate_type='out'
			               AND p.id IS NOT NULL AND rd.id IS NOT NULL AND rd.quantity=cast(f.mat_num AS numeric)
			               AND rd.source_stock_quantity>=rd.quantity
			               AND (nullif(btrim(rd.mat_barcode),'') IS NULL OR rd.source_stock_quantity=rd.quantity)
			               AND count(*) OVER (PARTITION BY c.id,rd.id)=1
			               AND count(*) OVER (PARTITION BY c.id)=c.stock_line_count
			               AND sum(CASE WHEN f.operate_type='out' THEN cast(f.mat_num AS numeric) END)
			                   OVER (PARTITION BY f.source_flow_id)<=cast(p.mat_num AS numeric)
			               AND sum(cast(f.mat_num AS numeric)) OVER (PARTITION BY c.id)=c.total_quantity))
			         THEN true ELSE false END AS verified
			FROM mom_wms.wms_in_bill b
			JOIN mom_wms.wms_inout_flow f ON f.bill_id=b.id AND f.tenant_id=b.tenant_id AND f.factory_code=b.factory_code
			  AND f.del_flag='0' AND (f.warehouse_code=b.warehouse_code OR
			        (f.stock_proof_type='MES_FINISHED_GOODS_RECEIPT_REVERSAL' AND f.warehouse_code IN (:flowWarehouses)))
			LEFT JOIN mom_wms.wms_in_bill_detail d ON d.bill_id=b.id AND d.id=f.bill_detail_id AND d.tenant_id=b.tenant_id
			  AND d.factory_code=b.factory_code AND d.warehouse_code=b.warehouse_code AND d.del_flag='0'
			LEFT JOIN mom_wms.wms_in_notice_detail nd ON nd.notice_id=b.notice_id AND nd.id=d.notice_detail_id
			  AND nd.tenant_id=b.tenant_id AND nd.factory_code=b.factory_code AND nd.warehouse_code=b.warehouse_code AND nd.del_flag='0'
			LEFT JOIN mom_wms.wms_inout_flow p ON p.id=f.source_flow_id AND p.tenant_id=f.tenant_id AND p.factory_code=f.factory_code
			  AND p.warehouse_code=b.warehouse_code AND p.source_stock_id IS NOT NULL AND p.bill_id=b.id
			  AND p.bill_type='product' AND p.mat_code=d.mat_code AND p.mat_unit=d.mat_unit AND p.mat_num=d.mat_num
			  AND p.site_code IS NOT DISTINCT FROM d.site_code
			  AND nullif(p.mat_batch,'') IS NOT DISTINCT FROM nullif(d.mat_batch,'')
			  AND nullif(p.mat_barcode,'') IS NOT DISTINCT FROM nullif(d.mat_barcode,'')
			  AND p.bill_detail_id=d.id AND p.source_in_bill_id=b.id AND p.source_in_bill_detail_id=d.id AND p.del_flag='0'
			  AND p.stock_proof_type='MES_FINISHED_GOODS_RECEIPT' AND p.operate_type='in' AND p.source_mes_inbound_request_id=:request
			LEFT JOIN mom_wms.wms_finished_goods_receipt_correction c ON f.stock_proof_type='MES_FINISHED_GOODS_RECEIPT_REVERSAL'
			  AND c.notice_id=b.notice_id AND c.tenant_id=b.tenant_id AND c.factory_code=b.factory_code AND c.del_flag='0'
			  AND c.status='EXECUTED' AND c.source_mes_inbound_request_id=:request AND c.source_request_fingerprint=:fingerprint
			  AND f.operation_request_id=concat('FINISHED-GOODS-REVERSE:',c.id,':',f.source_stock_id)
			LEFT JOIN mom_wms.wms_finished_goods_receipt_correction_detail rd ON rd.correction_id=c.id
			  AND rd.tenant_id=c.tenant_id AND rd.factory_code=c.factory_code AND rd.del_flag='0' AND rd.stock_id=f.source_stock_id
			  AND rd.source_in_bill_id=b.id AND rd.source_in_bill_detail_id=d.id AND rd.warehouse_code=f.warehouse_code
			  AND rd.mat_code=f.mat_code AND rd.mat_unit=f.mat_unit AND rd.site_code IS NOT DISTINCT FROM f.site_code
			  AND nullif(rd.mat_batch,'') IS NOT DISTINCT FROM nullif(f.mat_batch,'')
			  AND nullif(rd.mat_barcode,'') IS NOT DISTINCT FROM nullif(f.mat_barcode,'')
			WHERE b.tenant_id=:tenant AND b.factory_code=:factory AND b.warehouse_code=:warehouse AND b.bill_type='product'
			  AND b.notice_id=:notice AND b.del_flag='0'
			  AND f.stock_proof_type IN ('MES_FINISHED_GOODS_RECEIPT','MES_FINISHED_GOODS_RECEIPT_REVERSAL')
			""";

	/** 核对整张通知的所有流水，翻页只影响明细展示。 */
	private Totals totals(MapSqlParameterSource params) {
		return db.queryForObject("""
				SELECT count(*) AS lines, count(CASE WHEN NOT verified THEN 1 END) AS unverified,
				       coalesce(sum(CASE WHEN operate_type='in' THEN cast(mat_num AS numeric) END),0) AS received,
				       coalesce(sum(CASE WHEN operate_type='out' THEN cast(mat_num AS numeric) END),0) AS reversed,
				       count(*) FILTER (WHERE receipt_container IS NULL) AS missing_container,
				       coalesce(sum(mat_num::numeric) FILTER (WHERE operate_type='in' AND receipt_container=:container),0) AS box_in,
				       coalesce(sum(mat_num::numeric) FILTER (WHERE operate_type='out' AND receipt_container=:container),0) AS box_out,
				       count(*) FILTER (WHERE nullif(btrim(mat_barcode),'') IS NULL) AS missing_barcode,
				       coalesce(sum(mat_num::numeric) FILTER (WHERE operate_type='in' AND mat_barcode=:barcode),0) AS barcode_in,
				       coalesce(sum(mat_num::numeric) FILTER (WHERE operate_type='out' AND mat_barcode=:barcode),0) AS barcode_out
				FROM (
				""" + MOVEMENTS + ") facts", params, (row, index) -> new Totals(row.getLong("lines"),
				row.getLong("unverified"), row.getBigDecimal("received"), row.getBigDecimal("reversed"),
				row.getLong("missing_container"), row.getBigDecimal("box_in"), row.getBigDecimal("box_out"),
				row.getLong("missing_barcode"), row.getBigDecimal("barcode_in"), row.getBigDecimal("barcode_out")));
	}

	/** 检查反向缺件，避免终态单据及通知账都漏记流水时，把空集合误判成已核平的零。 */
	private boolean hasMissingPosting(MapSqlParameterSource params) {
		String missingBill = "SELECT 1" + BILLS + """
				  AND b.state IN ('2','12') AND (
				    NOT EXISTS (SELECT 1 FROM mom_wms.wms_in_bill_detail d WHERE d.bill_id=b.id
				      AND d.tenant_id=b.tenant_id AND d.factory_code=b.factory_code AND d.warehouse_code=b.warehouse_code AND d.del_flag='0')
				    OR EXISTS (SELECT 1 FROM mom_wms.wms_in_bill_detail d WHERE d.bill_id=b.id
				      AND d.tenant_id=b.tenant_id AND d.factory_code=b.factory_code AND d.warehouse_code=b.warehouse_code AND d.del_flag='0'
				      AND NOT EXISTS (SELECT 1 FROM mom_wms.wms_inout_flow f WHERE f.bill_id=b.id AND f.bill_detail_id=d.id
				        AND f.tenant_id=b.tenant_id AND f.factory_code=b.factory_code AND f.warehouse_code=b.warehouse_code
				        AND f.del_flag='0' AND f.stock_proof_type='MES_FINISHED_GOODS_RECEIPT' AND f.operate_type='in')))
				""";
		String missingCorrection = """
				SELECT 1 FROM mom_wms.wms_finished_goods_receipt_correction c
				WHERE c.tenant_id=:tenant AND c.factory_code=:factory AND c.notice_id=:notice AND c.del_flag='0' AND c.status='EXECUTED'
				  AND (c.stock_line_count IS NULL OR c.stock_line_count<=0 OR c.stock_line_count<>(
				    SELECT count(*) FROM mom_wms.wms_finished_goods_receipt_correction_detail d
				    WHERE d.correction_id=c.id AND d.tenant_id=c.tenant_id AND d.factory_code=c.factory_code AND d.del_flag='0')
				    OR EXISTS (
				      SELECT 1 FROM mom_wms.wms_finished_goods_receipt_correction_detail d
				      WHERE d.correction_id=c.id AND d.tenant_id=c.tenant_id AND d.factory_code=c.factory_code AND d.del_flag='0'
				        AND NOT EXISTS (
				          SELECT 1 FROM mom_wms.wms_inout_flow f JOIN mom_wms.wms_in_bill b ON b.id=f.bill_id
				            AND b.tenant_id=c.tenant_id AND b.factory_code=c.factory_code AND b.notice_id=c.notice_id
				            AND b.warehouse_code=:warehouse AND b.bill_type='product' AND b.del_flag='0'
				          WHERE f.tenant_id=c.tenant_id AND f.factory_code=c.factory_code AND f.del_flag='0'
				            AND f.warehouse_code=d.warehouse_code AND f.warehouse_code IN (:flowWarehouses)
				            AND f.source_stock_id=d.stock_id AND f.stock_proof_type='MES_FINISHED_GOODS_RECEIPT_REVERSAL'
				            AND f.operate_type='out' AND f.operation_request_id=concat('FINISHED-GOODS-REVERSE:',c.id,':',d.stock_id)
				            AND f.source_mes_inbound_request_id=:request)))
				""";
		return Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS (" + missingBill + ") OR EXISTS ("
				+ missingCorrection + ")", params, Boolean.class));
	}

	/** 空红冲累计仅在实物反向流水亦为零时按首次未红冲解释。 */
	private String discrepancy(Original notice, Product product, Totals totals, BillLedger bills) {
		if (!notice.identifiable()) {
			return "原 MES 入库申请或指纹缺失";
		}
		if (product.material() == null || product.material().isBlank() || product.unit() == null || product.unit().isBlank()) {
			return "通知明细未能确认唯一物料和基本单位";
		}
		BigDecimal reversed = Objects.requireNonNullElse(notice.reversed(), BigDecimal.ZERO);
		if (bills.awaitingPosting() == null) {
			return "入库单状态、登记数量或来源明细待核";
		}
		if (notice.requested() == null || notice.requested().signum() <= 0 || notice.registered() == null
				|| notice.unregistered() == null || notice.unregistered().signum() < 0
				|| notice.requested().compareTo(notice.registered().add(notice.unregistered())) != 0
				|| notice.registered().compareTo(totals.received().add(bills.awaitingPosting())) != 0) {
			return "通知登记量与未过账入库单、正向库存流水尚未核平";
		}
		if (totals.unverified() != 0
				|| totals.reversed().compareTo(reversed) != 0 || totals.reversed().compareTo(totals.received()) > 0) {
			return "通知累计量与原入库、红冲流水尚未核平";
		}
		return null;
	}

	private static String decimal(BigDecimal value) {
		return value == null ? null : value.stripTrailingZeros().toPlainString();
	}

	/** WMS 通知原件的组织内主键、状态、仓库、MES 请求及基本单位数量。 */
	private record Original(Long id, String state, String warehouse, String request, String fingerprint,
			BigDecimal requested, BigDecimal registered, BigDecimal unregistered, BigDecimal reversed) {
		boolean identifiable() {
			return request != null && fingerprint != null && fingerprint.matches("[a-fA-F0-9]{64}");
		}
	}

	/** 原通知状态只在汇总入口判定；旧作废必须已有实际仓库作废凭证。 */
	private record AttainmentOrigin(Original notice, boolean recordedVoid) {
		boolean hasKnownState() {
			return switch (Objects.requireNonNullElse(notice.state(), "")) {
				case "0", "1", "2" -> true;
				case "3" -> recordedVoid;
				default -> false;
			};
		}
	}

	/** 实物流所在的实际仓范围，含已转仓后发生的红冲。 */
	private record PostingWarehouses(List<String> readable, boolean complete) {
	}

	/** 通知过账量沿同一核账结果返回；仓库范围或原件有缺口时数量为空。 */
	private record WmsPosting(BillLedger bills, Totals totals, String gap) {
		static WmsPosting unverified(String gap) {
			return new WmsPosting(null, null, gap);
		}

		BigDecimal received() {
			return gap == null ? totals.received() : null;
		}

		BigDecimal reversed() {
			return gap == null ? totals.reversed() : null;
		}

		BigDecimal net() {
			return gap == null ? totals.received().subtract(totals.reversed()) : null;
		}
	}

	/** 按原通知核过的入库单，以及所有未过账单的登记量；未核清时登记合计为空。 */
	private record BillLedger(List<Bill> entries, BigDecimal awaitingPosting) {
	}

	/** 唯一物料及基本单位，由通知明细取得。 */
	private record Product(String material, String unit) {
	}

	/** 当次快照中全通知的流水行数、待核行数及正反向数量。 */
	private record Totals(long count, long unverified, BigDecimal received, BigDecimal reversed,
			long missingContainer, BigDecimal boxIn, BigDecimal boxOut,
			long missingBarcode, BigDecimal barcodeIn, BigDecimal barcodeOut) {

		/** 合收未扫码的流水可能属于所选实物，此时保留整单收货结果，条码数量留待核对。 */
		BarcodeReceipt barcodeReceipt(String code, String noticeGap) {
			if (code == null) {
				return null;
			}
			String gap = noticeGap;
			if (gap == null && missingBarcode > 0) {
				gap = "部分已过账实物未记录条码";
			}
			if (gap == null && barcodeOut.compareTo(barcodeIn) > 0) {
				gap = "该条码累计红冲超过原实收";
			}
			if (gap != null) {
				return new BarcodeReceipt(code, null, null, null, gap);
			}
			return new BarcodeReceipt(code, decimal(barcodeIn), decimal(barcodeOut), decimal(barcodeIn.subtract(barcodeOut)), null);
		}

		/** 未登记容器的流水可能属于所选箱。整单或箱归属待核时，不能把命中行的小计当作实收。 */
		ContainerReceipt containerReceipt(String code, String noticeGap) {
			if (code == null) {
				return null;
			}
			String gap = noticeGap;
			if (gap == null && missingContainer > 0) {
				gap = "部分原入库流水与入库单明细未核清收货容器";
			}
			if (gap == null && boxOut.compareTo(boxIn) > 0) {
				gap = "该容器累计红冲超过原实收";
			}
			if (gap != null) {
				return new ContainerReceipt(code, null, null, null, gap);
			}
			return new ContainerReceipt(code, decimal(boxIn), decimal(boxOut), decimal(boxIn.subtract(boxOut)), null);
		}
	}
}
