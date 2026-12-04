package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.kitex.mom.qms.dto.inspection.QmsProcedureDispositionContract;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.dto.MesDispositionPreparation;
import com.kitex.mom.mes.dto.MesDispositionPreparation.Completion;
import com.kitex.mom.mes.dto.MesDispositionPreparation.Posting;
import com.kitex.mom.mes.dto.MesDispositionPreparation.PostingView;
import com.kitex.mom.mes.dto.MesDispositionPreparation.Receipt;
import com.kitex.mom.mes.dto.MesDispositionPreparation.Selection;
import com.kitex.mom.mes.dto.MesInspectionRevisionExecutionDTO;
import com.kitex.mom.mes.mapper.MesInspectionEventStateMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/** 退回前保全选定的放行库存。与生产、包装和入库共用工单互斥，登记后由统一写门与库存行保护阻止占用。 */
@Service
@RequiredArgsConstructor
public class MesDispositionPreparationService {
	private static final ObjectMapper JSON = new ObjectMapper();
	private final JdbcTemplate db;
	private final MesActualFactoryAccessService access;
	private final MesProductionTaskLock production;
	private final MesInspectionEventStateMapper events;
	private final MesDispositionReturnStockReader sources;
	private final MesDispositionStockPositionReader positions;
	@Value("${mom.qms-inspection-revision.delivery-secret:}")
	private String secret;

	/** 同一申请先串行，随后才锁工单及库存。先到的取消也落永久原件，迟到的准备不会重新封存。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public Receipt receive(MesInspectionRevisionExecutionDTO cmd) {
		String factory = access.require("write");
		require(cmd != null && MesDispositionPreparation.supported(cmd.getOperation()), "保全办理动作无效");
		var s = authenticated(cmd, factory);
		long id = cmd.getRequestId();
		db.queryForObject("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(?,0))", Integer.class,
				"MES_DISPOSITION_PREPARATION_V1/" + id);
		var existing = db.query("""
				SELECT phase,selection FROM mom_mes.mes_disposition_return_hold
				WHERE id=? AND tenant_id=? AND factory_code=? FOR UPDATE
				""", (r, i) -> new Receipt(r.getString(1), parse(r.getString(2))), id, cmd.getTenantId(), factory);
		boolean cancel = MesDispositionPreparation.CANCEL.equals(cmd.getOperation());
		if (!existing.isEmpty()) {
			var old = existing.get(0);
			require(old.selection().equals(s), "该申请已用于不同的退回实物");
			if (!cancel || "CANCELED".equals(old.phase())) {
				return old;
			}
			require(db.update("""
					UPDATE mom_mes.mes_disposition_return_hold
					SET phase='CANCELED',ended_by=?,ended_at=current_timestamp
					WHERE id=? AND tenant_id=? AND factory_code=? AND phase='HELD'
					""", SecurityUtils.getUser().getId(), id, cmd.getTenantId(), factory) == 1, "原保全已变化");
		} else if (cancel) {
			insert(cmd, null, null, null, true);
		} else {
			var eligible = eligible(cmd, s, false);
			insert(cmd, eligible.root(), eligible.report(), eligible.stock(), false);
		}
		return new Receipt(cancel ? "CANCELED" : "HELD", s);
	}

	/**
	 * 接收 QMS 明确签发的实物入账命令，在原申请锁内恢复首次回执。原申请仍保全工单，
	 * 直至质量端完成减量确认。普通准备、取消或其他业务的签名不能发起入账。
	 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public Posting post(MesInspectionRevisionExecutionDTO cmd) {
		String factory = access.require("write");
		require(cmd != null && MesDispositionPreparation.POST.equals(cmd.getOperation()), "实物入账动作无效");
		var selection = authenticated(cmd, factory);
		db.queryForObject("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(?,0))", Integer.class,
				"MES_DISPOSITION_PREPARATION_V1/" + selection.caseId());
		var holds = db.query("""
				SELECT phase,selection FROM mom_mes.mes_disposition_return_hold
				WHERE id=? AND tenant_id=? AND factory_code=? FOR UPDATE
				""", (r, i) -> new Receipt(r.getString(1), parse(r.getString(2))),
				cmd.getRequestId(), cmd.getTenantId(), factory);
		require(holds.size() == 1 && holds.get(0).selection().equals(selection), "缺少同一份已复核实物选择");
		var original = posting(selection);
		if (original != null) {
			return original;
		}
		require("HELD".equals(holds.get(0).phase()), "只有已保全的原实物可以入账");
		require(Boolean.TRUE.equals(db.queryForObject("""
				SELECT current_setting('transaction_isolation')='read committed' AND mom_mes.disposition_stock_posting_ready_433()
				""", Boolean.class)), "MES 实物退回入账或保全守卫未就绪，请核对第 433 节和当前事务");
		var item = eligible(cmd, selection, true);
		long pendingStock = item.stockBefore().compareTo(BigDecimal.valueOf(selection.quantity())) == 0
				? item.stock() : IdWorker.getId();
		int inserted = db.update("""
				INSERT INTO mom_mes.mes_disposition_stock_posting
				  (id,tenant_id,factory_code,report_id,stock_id,pending_stock_id,proof_id,quantity,
				   stock_before,report_unit,released_before,pending_before,posted_by)
				SELECT ?,?,?,?,?,?,?,?,?,r.report_unit,r.quality_released_num,r.quality_pending_num,?
				FROM mom_mes.mes_task_report r WHERE r.id=? AND r.tenant_id=? AND r.factory_code=?
				  AND r.quality_released_num=? AND r.del_flag='0'
				""", cmd.getRequestId(), cmd.getTenantId(), factory, item.report(), item.stock(), pendingStock,
				Long.valueOf(selection.proofId()), selection.quantity(), item.stockBefore(), SecurityUtils.getUser().getId(),
				item.report(), cmd.getTenantId(), factory, item.releasedBefore());
		require(inserted == 1, "报工在入账前已变化");
		Boolean applied = db.queryForObject("""
				SELECT EXISTS (
				    SELECT 1 FROM mom_mes.mes_disposition_stock_posting b
				    JOIN mom_mes.mes_task_report r ON r.id=b.report_id AND r.tenant_id=b.tenant_id AND r.factory_code=b.factory_code
				    JOIN mom_mes.mes_warehouse_live_stock s ON s.id=b.pending_stock_id AND s.tenant_id=b.tenant_id
				        AND s.factory_code=b.factory_code AND s.source_report_id=r.id
				    WHERE b.id=? AND b.tenant_id=? AND b.factory_code=? AND s.inspection_status='PENDING' AND s.status='1'
				        AND s.num=b.quantity AND s.mat_unit=b.report_unit AND r.quality_released_num=b.released_before-b.quantity
				        AND r.quality_pending_num=b.pending_before+b.quantity
				)
				""", Boolean.class, cmd.getRequestId(), cmd.getTenantId(), factory);
		require(Boolean.TRUE.equals(applied), "实物入账与报工余额未同步，本次已回滚");
		var result = posting(selection);
		require(result != null, "实物入账缺少永久回执");
		return result;
	}

	/** 工单与申请锁内核对正式应用并解除保全。已办结的申请只回读首次回执，不触碰后来生产的库存。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public Completion complete(MesInspectionRevisionExecutionDTO cmd) {
		String factory = access.require("write");
		require(cmd != null && MesDispositionPreparation.COMPLETE.equals(cmd.getOperation()), "退回办结动作无效");
		var selection = authenticated(cmd, factory);
		long tenant = cmd.getTenantId();
		long id = cmd.getRequestId();
		db.queryForObject("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(?,0))", Integer.class,
				"MES_DISPOSITION_PREPARATION_V1/" + id);
		var roots = db.queryForList("""
				SELECT task_code FROM mom_mes.mes_disposition_return_hold
				WHERE id=? AND tenant_id=? AND factory_code=? AND phase IN ('HELD','COMPLETED')
				  AND selection::jsonb=CAST(? AS jsonb)
				""", String.class, id, tenant, factory, cmd.getIntent());
		require(roots.size() == 1, "原申请没有可核对的同厂生产保全");
		db.queryForObject("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(?,0))", Integer.class,
				MesProductionTaskLock.key(tenant, factory, roots.get(0)));
		require(Boolean.TRUE.equals(db.queryForObject("""
				SELECT current_setting('transaction_isolation')='read committed' AND mom_mes.disposition_stock_posting_ready_433()
					AND mom_mes.mom_procedure_disposition_ready_v1()=1 AND mom_mes.mom_inspection_event_application_ready_v1()=1
				""", Boolean.class)), "退回应用或库存保护未就绪");
		var receipts = db.query("""
				SELECT b.event_fingerprint,b.application_fingerprint,h.ended_by FROM mom_mes.mes_disposition_return_hold h
				CROSS JOIN LATERAL mom_mes.disposition_completion_basis_437(h.tenant_id,h.factory_code,h.id) b
				WHERE h.tenant_id=? AND h.factory_code=? AND h.id=? AND b.event_fingerprint=? FOR UPDATE OF h
				""", (r, i) -> new Completion(selection, r.getString(1), r.getString(2), r.getString(3)),
				tenant, factory, id, cmd.getOutcomeFingerprint());
		require(receipts.size() == 1, "MES 尚无与原申请一致的已应用退回回执，请核对质量事件后重试");
		var receipt = receipts.get(0);
		if (receipt.releasedBy() != null) {
			return receipt;
		}
		long actor = SecurityUtils.getUser().getId();
		require(db.update("""
				UPDATE mom_mes.mes_disposition_return_hold SET phase='COMPLETED',ended_by=?,ended_at=current_timestamp
				WHERE id=? AND tenant_id=? AND factory_code=? AND phase='HELD'
				""", actor, id, tenant, factory) == 1, "退回保全已变化，请按原号恢复");
		return new Completion(selection, receipt.eventFingerprint(), receipt.applicationFingerprint(), Long.toString(actor));
	}

	/** 查阅同工厂、同检验任务与所选处置下的指定退回申请，返回已入账时的原回执。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public PostingView readPosting(long inspection, long event, String receipt, long id) {
		String factory = access.require("read");
		var rows = db.query("""
				SELECT selection FROM mom_mes.mes_disposition_return_hold
				WHERE id=? AND tenant_id=? AND factory_code=? AND stock_id IS NOT NULL
				""", (r, i) -> parse(r.getString(1)), id, TenantContextHolder.getTenantId(), factory);
		require(rows.size() == 1, "当前工厂没有该退回申请的实物凭证");
		var selection = rows.get(0);
		require(selection.inspectionId().equals(Long.toString(inspection)) && selection.eventId().equals(Long.toString(event))
				&& selection.receiptId().equals(receipt) && selection.caseId().equals(Long.toString(id))
				&& selection.tenantId().equals(TenantContextHolder.getTenantId().toString()) && selection.factoryCode().equals(factory),
				"退回申请与当前原质检处置不符");
		return new PostingView(selection, SecurityUtils.getUser().getId().toString(), posting(selection));
	}

	/** 回看办理当时的库存与报工余额，不以之后的仓储实数重新计算旧回执。 */
	private Posting posting(Selection s) {
		var rows = db.query("""
				SELECT report_id,stock_id,pending_stock_id,report_unit,stock_before,released_before-quantity AS released_after,
				       pending_before+quantity AS pending_after,posted_by
				FROM mom_mes.mes_disposition_stock_posting WHERE id=? AND tenant_id=? AND factory_code=?
				""", (r, i) -> new Posting(s, r.getString("report_id"), r.getString("stock_id"), r.getString("pending_stock_id"),
				r.getString("report_unit"), r.getBigDecimal("stock_before").toPlainString(), r.getBigDecimal("released_after").toPlainString(),
				r.getBigDecimal("pending_after").toPlainString(), r.getString("posted_by")),
				Long.valueOf(s.caseId()), Long.valueOf(s.tenantId()), s.factoryCode());
		return rows.isEmpty() ? null : rows.get(0);
	}

	/** 原件及现场当前余额，保全或入账事务结束后不能作为下一次写入的依据。 */
	private record Eligible(String root, long report, long stock, BigDecimal stockBefore, BigDecimal releasedBefore) {
	}

	/** 锁后用当前事件头、原处置保底份额及原报工现存重新核对。已到下游且去向未能证明时不能封存。 */
	private Eligible eligible(MesInspectionRevisionExecutionDTO cmd, Selection s, boolean held) {
		long inspection = Long.parseLong(s.inspectionId());
		long event = Long.parseLong(s.eventId());
		long proof = Long.parseLong(s.proofId());
		long tenant = cmd.getTenantId();
		String factory = cmd.getFactoryCode();
		var origin = events.original(event, tenant, factory);
		require(origin != null && Objects.equals(origin.getTaskId(), inspection), "原放行事件尚未收妥");
		var seen = events.state(origin.getGenRecordId(), tenant, factory, false);
		require(seen != null, "缺少原检验应用状态");
		if (held) {
			// 只允许已核实的本申请在自身保全中入账，仍与其他生产写入共用根互斥。
			require(Integer.valueOf(1).equals(db.queryForObject(
					"SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(?,0))", Integer.class,
					MesProductionTaskLock.key(tenant, factory, seen.getTaskCode()))), "未取得原工单锁");
		} else {
			production.lock(seen.getTaskCode());
		}
		var state = events.state(origin.getGenRecordId(), tenant, factory, true);
		require(state != null && Objects.equals(seen.getTaskCode(), state.getTaskCode())
				&& Objects.equals(inspection, state.getInspectionId()) && "ACTIVE".equals(state.getStatus())
				&& s.headId().equals(Objects.toString(state.getLastEventId(), ""))
				&& s.fingerprint().equals(state.getLastFingerprint())
				&& Objects.equals(state.getLastSequence(), events.latestSequence(origin.getGenRecordId(), tenant, factory)),
				"现场有待同步或已变化的质量依据，请先核对原任务");
		var page = sources.read(inspection, event, s.receiptId(), proof - 1);
		require(page.reason() == null && !page.items().isEmpty() && s.proofId().equals(page.items().get(0).proofId()),
				"该放行凭证未唯一归入原处置");
		var item = page.items().get(0);
		BigDecimal quantity = BigDecimal.valueOf(s.quantity());
		// 同一放行可分次退回。凭证份额只扣此处置在本凭证已用的量，库存余额扣原库存上的全部已办量。
		require(enough(item.remainingMinimum(), quantity), "此凭证的原处置剩余份额不足");
		long stock = Long.parseLong(item.stockId());
		long report = Long.parseLong(item.reportId());
		BigDecimal returned = db.queryForObject("""
				SELECT coalesce(sum(quantity),0) FROM mom_mes.mes_disposition_stock_posting
				WHERE tenant_id=? AND factory_code=? AND stock_id=? AND report_id=?
				""", BigDecimal.class, tenant, factory, stock, report);
		var locked = db.queryForList("""
				SELECT id FROM mom_mes.mes_warehouse_live_stock
				WHERE id=? AND tenant_id=? AND factory_code=? AND source_report_id=? AND del_flag='0' FOR UPDATE
				""", Long.class, stock, tenant, factory, report);
		require(locked.size() == 1, "所选实物已变化或已移出原库存");
		var p = positions.read(inspection, event, s.receiptId(), proof);
		require("RELEASED".equals(p.stockStatus()) && Boolean.valueOf(held).equals(p.inventoryLocked())
				&& p.stockQuantity() != null && new BigDecimal(p.stockQuantity()).compareTo(new BigDecimal(item.converted()).subtract(returned)) == 0
				&& enough(p.stockQuantity(), quantity) && enough(p.reportReleased(), quantity), "原报工或实物当前可用量不足");
		require(p.inboundGap() == null && zero(p.inbound()), "原报工仍有成品入库占用或回执待核");
		var pack = p.packaging();
		require(p.packagingGap() == null && (pack == null || (pack.gap() == null && zero(pack.packed()) && zero(pack.staged()))),
				"原报工存在封箱、待封或待核包装，请先查原箱");
		require(p.wipTransfers() == 0 && downstreamClear(tenant, factory, report, stock), "原报工已有转运或使用记录，请先核对下游实物");
		return new Eligible(state.getTaskCode(), report, stock, new BigDecimal(p.stockQuantity()), new BigDecimal(p.reportReleased()));
	}

	/** 已关闭的转运也可能已经实收；只有全部退还、无损失且未留在下游的凭证可放行。 */
	private boolean downstreamClear(long tenant, String factory, long report, long stock) {
		Long used = db.queryForObject("""
				SELECT (SELECT count(*) FROM mom_mes.mes_warehouse_inout WHERE tenant_id=? AND factory_code=?
				         AND source_stock_id=? AND (operate_type IS DISTINCT FROM 'in' OR stock_before_num IS DISTINCT FROM 0))
				    + count(*) FROM mom_mes.mes_wip_transfer WHERE tenant_id=? AND factory_code=? AND source_report_id=?
				AND (status IS DISTINCT FROM 'CLOSED' OR quantity IS NULL OR returned_quantity IS NULL
				  OR quantity<>returned_quantity OR coalesce(lost_quantity,0)<>0
				  OR coalesce(quarantined_quantity,0)<>0 OR coalesce(remaining_quantity,0)<>0)
				""", Long.class, tenant, factory, stock, tenant, factory, report);
		return Long.valueOf(0).equals(used);
	}

	private void insert(MesInspectionRevisionExecutionDTO cmd, String root, Long report, Long stock, boolean cancel) {
		var actor = SecurityUtils.getUser().getId();
		require(db.update("""
				INSERT INTO mom_mes.mes_disposition_return_hold
				(id,tenant_id,factory_code,selection,phase,task_code,report_id,stock_id,received_by,ended_by,ended_at)
				VALUES (?,?,?,?,?,?,?,?,?,?,CASE WHEN ? THEN current_timestamp ELSE NULL END)
				""", cmd.getRequestId(), cmd.getTenantId(), cmd.getFactoryCode(), cmd.getIntent(), cancel ? "CANCELED" : "HELD",
				root, report, stock, actor, cancel ? actor : null, cancel) == 1, "现场保全回执未登记");
	}

	private Selection authenticated(MesInspectionRevisionExecutionDTO c, String factory) {
		long now = Instant.now().getEpochSecond();
		require(c != null && c.getIssuedAt() != null
				&& c.getIssuedAt() >= now - 300 && c.getIssuedAt() <= now + 300 && c.getIntent() != null
				&& c.getIntent().length() <= 4096 && c.getNonce() != null && c.getNonce().length() == 36
				&& c.signatureMatches(secret) && QmsProcedureDispositionContract.hash(c.getIntent()).equals(c.getIntentFingerprint())
				&& Objects.equals(c.getTenantId(), TenantContextHolder.getTenantId()) && factory.equals(c.getFactoryCode())
				&& SecurityUtils.getUser().getId().toString().equals(c.getOutcome()), "实物选择签名、组织或办理身份无效");
		var s = parse(c.getIntent());
		require(c.getTenantId().toString().equals(s.tenantId()) && factory.equals(s.factoryCode())
				&& c.getRequestId() != null && c.getRequestId().toString().equals(s.caseId()) && s.quantity() > 0
				&& s.fingerprint() != null && s.fingerprint().matches("[0-9a-f]{64}"), "实物选择与申请身份不符");
		for (String id : new String[]{s.caseId(), s.inspectionId(), s.receiptId(), s.eventId(), s.headId(), s.proofId(), s.openedBy()}) {
			require(id != null && id.matches("[1-9][0-9]{0,18}") && new BigDecimal(id).compareTo(BigDecimal.valueOf(Long.MAX_VALUE)) <= 0,
					"实物选择原件号无效");
		}
		return s;
	}

	private static Selection parse(String text) {
		try {
			return JSON.readValue(text, Selection.class);
		} catch (Exception invalid) {
			throw new CheckedException("实物选择原文无效", invalid);
		}
	}

	private static boolean enough(String quantity, BigDecimal minimum) {
		return quantity != null && new BigDecimal(quantity).compareTo(minimum) >= 0;
	}

	private static boolean zero(String quantity) {
		return quantity != null && new BigDecimal(quantity).signum() == 0;
	}

	private static void require(boolean ok, String message) {
		if (!ok) {
			throw new CheckedException(message);
		}
	}
}
