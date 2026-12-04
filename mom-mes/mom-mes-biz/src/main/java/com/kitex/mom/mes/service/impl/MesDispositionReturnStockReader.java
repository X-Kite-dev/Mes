package com.kitex.mom.mes.service.impl;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.dto.MesDispositionStockPage;
import com.kitex.mom.mes.mapper.MesInspectionEventStateMapper;
import com.kitex.mom.qms.dto.inspection.QmsProcedureDispositionContract;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

/** 按不可变的检验原件、连续的应用快照及转换凭证，核对指定放行处置的实物份额。 */
@Service
@RequiredArgsConstructor
public class MesDispositionReturnStockReader {
	private static final ObjectMapper JSON = new ObjectMapper()
			.enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
	private static final String PROOFS = """
			FROM mom_mes.mes_quality_stock_proof p
			WHERE p.tenant_id=:tenant AND p.factory_code=:factory AND p.inspection_event_id=:closing
			""";
	private static final String FRAMES = """
			SELECT a.id,a.sequence_no,a.event_fingerprint,
				a.decision_snapshot,a.decision_fingerprint,i.event_type,i.payload,i.fingerprint
			FROM mom_mes.mes_inspection_event_application a
			JOIN mom_mes.mes_inspection_event_inbox i
			  ON i.id=a.id AND i.tenant_id=a.tenant_id AND i.factory_code=a.factory_code
			 AND i.gen_record_id=a.gen_record_id AND i.task_id=a.inspection_id AND i.sequence_no=a.sequence_no
			WHERE a.tenant_id=:tenant AND a.factory_code=:factory AND a.gen_record_id=:record
			  AND a.inspection_id=:inspection AND a.sequence_no<=:sequence
			ORDER BY a.sequence_no DESC LIMIT 32
			""";
	private final MesActualFactoryAccessService access;
	private final MesInspectionEventStateMapper states;
	private final MesInspectionEventApplicationQuery applications;
	private final NamedParameterJdbcTemplate db;

	/** 每页在同一读快照内核实原任务、处置回执、单位及实际放行量。历史无凭证时不推算。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public MesDispositionStockPage read(Long inspection, Long event, String receipt, long after) {
		String factory = access.require("read");
		Long tenant = TenantContextHolder.getTenantId();
		require(inspection != null && inspection > 0 && event != null && event > 0 && after >= 0
				&& receipt != null && receipt.matches("[1-9][0-9]{0,18}"), "原任务、处置或翻页位置无效");
		var original = states.original(event, tenant, factory);
		require(original != null && inspection.equals(original.getTaskId()), "当前工厂尚未收到该任务的原处置，请核对报检号及投递状态");
		var detail = applications.applicationDetail(original.getGenRecordId(), event);
		var disposition = detail.disposition();
		require(disposition != null && receipt.equals(disposition.receiptId()), "所选回执与已应用处置事件不一致");
		var params = new MapSqlParameterSource("tenant", tenant).addValue("factory", factory)
				.addValue("inspection", inspection).addValue("record", original.getGenRecordId())
				.addValue("sequence", original.getSequenceNo()).addValue("after", after);
		var source = new Source(detail, inspection.toString(), event.toString(), receipt, disposition.quantity());
		if (detail.stockEffectCount() == null) {
			return source.pending("历史应用缺少逐笔库存转换依据");
		}
		// 后件先抵达时，中间事件只留待应用快照，真正的库存转换可能出现在后一份处置。
		var closing = db.queryForList("""
				SELECT a.sequence_no FROM mom_mes.mes_inspection_event_application a
				WHERE a.tenant_id=:tenant AND a.factory_code=:factory AND a.gen_record_id=:record
				  AND a.inspection_id=:inspection AND a.sequence_no>=:sequence
				  AND EXISTS (SELECT 1 FROM mom_mes.mes_quality_stock_proof p WHERE p.tenant_id=a.tenant_id
				    AND p.factory_code=a.factory_code AND p.inspection_event_id=a.id)
				ORDER BY a.sequence_no LIMIT 1
				""", params, Long.class);
		if (closing.isEmpty()) {
			return source.pending("尚无可核对的实物放行凭证");
		}

		var frames = new Frames(params, closing.get(0));
		Frame last = frames.next();
		if (!last.disposition() || !last.singleGate("ACTIVE", inspection)) {
			return source.pending("实际转换涉及其他质量判定，无法将实物单独归属于本处置");
		}
		params.addValue("closing", last.id());
		var totals = db.queryForObject("""
				SELECT count(*) AS n,coalesce(sum(quantity),0) AS quantity,count(DISTINCT mat_unit) AS units,
					count(CASE WHEN after_inspection_status<>'RELEASED' OR after_inspection_status IS NULL
						OR quantity IS NULL OR quantity<=0 OR nullif(trim(mat_unit),'') IS NULL THEN 1 END) AS invalid
				""" + PROOFS, params, (r, i) -> new Totals(r.getLong("n"), r.getBigDecimal("quantity"),
				r.getInt("units"), r.getLong("invalid")));
		require(totals != null && last.count() == totals.count(), "事件应用与实物转换凭证笔数不符");
		if (totals.invalid() != 0 || totals.units() != 1) {
			return source.pending("存在混合单位、判退或未核实的转换凭证");
		}
		var end = last.parsed();
		BigDecimal closingUsable = BigDecimal.valueOf(end.after().get("usableNum").intValue());
		if (!last.hasReleased(closingUsable)
				|| !last.gate().path("qmsUsableNum").equals(end.after().get("usableNum"))) {
			return source.pending("MES 累计放行与所选质检任务的实际处置口径不同");
		}

		BigDecimal opening = closingUsable.subtract(totals.quantity());
		var cursor = last;
		var accepted = end;
		boolean found = false;
		while (true) {
			found |= cursor.id() == event;
			var prior = frames.next();
			cursor.verifyPredecessor(prior);
			if (!prior.disposition() || !prior.singleGate("PENDING", inspection)) {
				if (!found || !prior.sameSingleGate(inspection) || !prior.hasReleased(opening)
						|| (prior.disposition() && !prior.singleGate("ACTIVE", inspection))
						|| BigDecimal.valueOf(accepted.before().get("usableNum").intValue()).compareTo(opening) != 0) {
					return source.pending("原处置与实物放行份额尚未核平");
				}
				break;
			}
			if (prior.count() != 0 || !prior.hasReleased(opening)) {
				return source.pending("中间事件已有其他库存变化，须复核原单");
			}
			cursor = prior;
			accepted = prior.parsed();
		}
		return rows(source, params, last.id(), totals.quantity());
	}

	/** 给出每笔库存凭证可证明的最少和最多归属量，游标使用原凭证 ID。 */
	private MesDispositionStockPage rows(Source source, MapSqlParameterSource params, long closing, BigDecimal total) {
		BigDecimal selected = BigDecimal.valueOf(source.quantity());
		require(selected.compareTo(total) <= 0, "所选处置量超过实际放行总数");
		params.addValue("receipt", source.receipt());
		var rows = db.query("""
				SELECT p.id,p.source_report_id,p.result_stock_id,p.quantity,p.mat_unit,
					(SELECT coalesce(sum(b.quantity),0) FROM mom_mes.mes_disposition_stock_posting b
					 JOIN mom_mes.mes_disposition_return_hold h ON h.id=b.id AND h.tenant_id=b.tenant_id AND h.factory_code=b.factory_code
					 WHERE b.tenant_id=p.tenant_id AND b.factory_code=p.factory_code AND b.proof_id=p.id
						AND h.selection::jsonb->>'receiptId'=:receipt) AS returned
				""" + PROOFS
				+ " AND p.id>:after ORDER BY p.id LIMIT 21", params, (r, i) -> {
			var moved = r.getBigDecimal("quantity");
			// 缺少逐件分配原件时，只承诺由数量守恒证明的范围，多笔上限不能相加。
			var minimum = selected.subtract(total.subtract(moved)).max(BigDecimal.ZERO);
			return new MesDispositionStockPage.Item(r.getString("id"), r.getString("source_report_id"),
					r.getString("result_stock_id"), number(moved), number(minimum), number(selected.min(moved)),
					r.getString("mat_unit"), number(minimum.subtract(r.getBigDecimal("returned")).max(BigDecimal.ZERO)));
		});
		return source.page(Long.toString(closing), number(total), null, rows.stream().limit(20).toList(), rows.size() > 20);
	}

	/** 按需倒序分批读取连续快照。校验原文指纹和前件，缺失页或断链不能降级成零。 */
	private final class Frames {
		private final MapSqlParameterSource params;
		private long sequence;
		private List<Frame> page = List.of();
		private int index;

		Frames(MapSqlParameterSource params, long sequence) {
			this.params = params;
			this.sequence = sequence;
		}

		Frame next() {
			require(sequence > 0 && sequence <= 5000, "原检验应用链不完整");
			if (index == page.size()) {
				page = db.query(FRAMES, params.addValue("sequence", sequence), (r, i) -> {
					String raw = r.getString("payload");
					String snapshot = r.getString("decision_snapshot");
					String fingerprint = MesInspectionEventProjection.hash(raw);
					require(fingerprint.equals(r.getString("fingerprint")) && fingerprint.equals(r.getString("event_fingerprint"))
							&& MesInspectionEventProjection.hash(snapshot).equals(r.getString("decision_fingerprint")),
							"原检验事件或应用快照指纹不符");
					return new Frame(r.getLong("id"), r.getLong("sequence_no"), r.getString("event_type"), raw,
							fingerprint, parse(snapshot));
				});
				index = 0;
			}
			require(index < page.size(), "原检验应用回执缺失");
			var frame = page.get(index++);
			var event = parse(frame.raw());
			require(frame.sequence() == sequence-- && event.path("sequenceNo").asLong(-1) == frame.sequence()
					&& frame.type().equals(event.path("eventType").textValue())
					&& Long.toString(frame.id()).equals(event.path("eventId").textValue())
					&& params.getValue("tenant").toString().equals(event.path("tenantId").textValue())
					&& params.getValue("factory").equals(event.path("factoryCode").textValue())
					&& params.getValue("inspection").toString().equals(event.path("taskId").textValue())
					&& frame.snapshot().path("schemaVersion").isInt() && frame.snapshot().get("schemaVersion").intValue() == 1
					&& Long.toString(frame.id()).equals(frame.snapshot().path("eventId").asText())
					&& params.getValue("record").toString().equals(frame.snapshot().path("genRecordId").asText())
					&& frame.fingerprint().equals(frame.snapshot().path("eventFingerprint").asText()), "事件应用次序或身份不符");
			return frame;
		}
	}

	private record Frame(long id, long sequence, String type, String raw, String fingerprint, JsonNode snapshot) {
		private boolean disposition() {
			return "DISPOSITION".equals(type);
		}

		private QmsProcedureDispositionContract.Parsed parsed() {
			return QmsProcedureDispositionContract.validateEvent(parse(raw));
		}

		private void verifyPredecessor(Frame prior) {
			QmsProcedureDispositionContract.verifyPredecessor(parse(raw), prior.raw());
		}

		private JsonNode gate() {
			return snapshot.path("decision").path("items").path(0);
		}

		private boolean sameSingleGate(Long inspection) {
			var items = snapshot.path("decision").path("items");
			return items.isArray() && items.size() == 1
					&& inspection.toString().equals(gate().path("inspectionId").asText())
					&& snapshot.path("genRecordId").asText().equals(gate().path("recordId").asText());
		}

		private boolean singleGate(String expected, Long inspection) {
			return sameSingleGate(inspection) && expected.equals(gate().path("qualityEventState").asText())
					&& Long.toString(id).equals(gate().path("qualityEventId").asText())
					&& fingerprint.equals(gate().path("qualityEventFingerprint").asText());
		}

		private boolean hasReleased(BigDecimal expected) {
			var released = snapshot.path("decision").path("releasedQuantity");
			return released.isNumber() && released.decimalValue().compareTo(expected) == 0;
		}

		private long count() {
			var count = snapshot.path("stockEffectCount");
			return count.isIntegralNumber() && count.canConvertToLong() ? count.longValue() : -1;
		}
	}

	private record Totals(long count, BigDecimal quantity, int units, long invalid) {
	}

	private record Source(MesInspectionEventApplicationQuery.ApplicationDetail detail, String inspection,
			String event, String receipt, int quantity) {
		private MesDispositionStockPage pending(String reason) {
			return page(null, null, reason, List.of(), false);
		}

		private MesDispositionStockPage page(String closing, String total, String reason,
				List<MesDispositionStockPage.Item> items, boolean more) {
			return new MesDispositionStockPage(detail.tenantId(), detail.factoryCode(), detail.actorId(), inspection,
					event, receipt, quantity, closing, total, reason, items, more);
		}
	}

	private static JsonNode parse(String raw) {
		try {
			return JSON.readTree(raw);
		} catch (Exception invalid) {
			throw new CheckedException("原检验事件或应用快照无法解析", invalid);
		}
	}

	private static String number(BigDecimal value) {
		return value.stripTrailingZeros().toPlainString();
	}

	private static void require(boolean valid, String message) {
		if (!valid) {
			throw new CheckedException(message);
		}
	}
}
