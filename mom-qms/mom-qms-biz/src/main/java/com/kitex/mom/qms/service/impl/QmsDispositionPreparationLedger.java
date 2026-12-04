package com.kitex.mom.qms.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.dto.MesDispositionPreparation.Completion;
import com.kitex.mom.mes.dto.MesDispositionPreparation.Posting;
import com.kitex.mom.mes.dto.MesDispositionPreparation.Receipt;
import com.kitex.mom.mes.dto.MesDispositionPreparation.Selection;
import com.kitex.mom.qms.mapper.QmsDispositionReturnMapper;
import com.kitex.mom.qms.mapper.QmsProcedureDispositionMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import static com.kitex.mom.qms.service.impl.QmsInspectionHistorySupport.require;

/** QMS 原申请的实物选择和跨域回执。在业务父锁内确认阶段，网络往返在本地事务外执行。 */
@Service
@RequiredArgsConstructor
public class QmsDispositionPreparationLedger {
	private static final ObjectMapper JSON = new ObjectMapper();
	private final JdbcTemplate db;
	private final QmsProcedureDispositionMapper tasks;
	private final QmsDispositionReturnMapper cases;
	private final QmsDispositionReturnService approvals;
	private final QmsInspectionHistorySupport access;

	/** 沿原质检任务读取办理进度，尚未选择实物时返回空。 */
	@Transactional(readOnly = true)
	public Receipt read(long task, long id) {
		String factory = access.requireRead();
		long tenant = TenantContextHolder.getTenantId();
		require(cases.byId(tenant, factory, task, id) != null, "当前任务没有此申请");
		return current(tenant, factory, task, id);
	}

	/** 先保存唯一目标再投递。解除只限尚未签发的准备，未知回执沿原号恢复。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public Receipt begin(long task, long id, Long proof, boolean cancel) {
		String factory = access.requireWrite();
		long tenant = TenantContextHolder.getTenantId();
		var lockedTask = tasks.parentLocked(task, tenant, factory);
		require(lockedTask != null, "当前工厂没有该质检任务");
		var old = current(tenant, factory, task, id);
		if (old != null) {
			require(!"POSTING".equals(old.phase()) && !"MES_POSTED".equals(old.phase()),
					"该申请已正式签发，请按原申请核对实物回执");
			if (cancel && !"CANCELED".equals(old.phase()) && !"CANCELING".equals(old.phase())) {
				move(old, "CANCELING");
				return new Receipt("CANCELING", old.selection());
			}
			require(cancel || (proof != null && proof.toString().equals(old.selection().proofId())
					&& ("PREPARING".equals(old.phase()) || "HELD".equals(old.phase()))), "此申请已有其他选定实物或已取消");
			return old;
		}
		require(!cancel && proof != null && proof > 0, "请先选择实际放行凭证");
		var row = approvals.approvedForPreparation(lockedTask, id);
		var choice = new Selection(Long.toString(tenant), factory, Long.toString(task), Long.toString(id),
				row.receiptId(), row.dispositionEventId(), row.headId(), row.fingerprint(), proof.toString(),
				row.quantity(), SecurityUtils.getUser().getId().toString());
		require(db.update("""
				INSERT INTO mom_qms.qms_disposition_return_preparation
					(id,tenant_id,factory_code,task_id,selection,phase)
				VALUES (?,?,?,?,?,'PREPARING')
				""", id, tenant, factory, task, encode(choice)) == 1, "实物选择未登记");
		return new Receipt("PREPARING", choice);
	}

	/** 取消优先。迟到的保全回执不能复活已申请解除的现场占用。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public Receipt acknowledge(Receipt sent, Receipt reply) {
		var s = sent.selection();
		long tenant = Long.parseLong(s.tenantId());
		long task = Long.parseLong(s.inspectionId());
		require(tasks.parentLocked(task, tenant, s.factoryCode()) != null, "原任务缺失");
		var now = current(tenant, s.factoryCode(), task, Long.parseLong(s.caseId()));
		String expected = "PREPARING".equals(sent.phase()) ? "HELD" : "CANCELED";
		require(now != null && now.selection().equals(s) && reply != null && s.equals(reply.selection())
				&& expected.equals(reply.phase()), "现场回执与原申请或实物不符，请沿原号恢复");
		if (!now.phase().equals(sent.phase())) {
			return now;
		}
		move(now, expected);
		return reply;
	}

	/**
	 * 在质检任务父锁内提交正式执行意向。首次签发重新核对原处置和复核版本；
	 * 恢复只认已提交的意向，不能把普通保全升级为实物入账。
	 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public Delivery beginPosting(long task, long id, boolean allowIssue) {
		String factory = access.requireWrite();
		long tenant = TenantContextHolder.getTenantId();
		var parent = tasks.parentLocked(task, tenant, factory);
		require(parent != null, "当前工厂没有该质检任务");
		var current = delivery(tenant, factory, task, id);
		if ("MES_POSTED".equals(current.phase())) {
			return current;
		}
		require("POSTING".equals(current.phase()) || (allowIssue && "HELD".equals(current.phase())),
				allowIssue ? "只有已保全的原申请可以签发" : "须有已签发的原申请才能恢复实物入账");
		require(Boolean.TRUE.equals(db.queryForObject("SELECT mom_qms.disposition_post_delivery_ready_434()", Boolean.class)),
				"实物退回签发守卫未就绪，请核对第 434 节");
		if ("POSTING".equals(current.phase())) {
			return current;
		}
		var approval = approvals.approvedForPreparation(parent, id);
		var selected = current.selection();
		require(selected.caseId().equals(approval.id()) && selected.receiptId().equals(approval.receiptId())
				&& selected.eventId().equals(approval.dispositionEventId()) && selected.headId().equals(approval.headId())
				&& selected.fingerprint().equals(approval.fingerprint()) && selected.quantity() == approval.quantity(),
				"已保全实物与当前复核原件不一致");
		require(db.update("""
				UPDATE mom_qms.qms_disposition_return_preparation
				SET phase='POSTING',issued_by=?,issued_at=current_timestamp,updated_at=current_timestamp
				WHERE tenant_id=? AND factory_code=? AND task_id=? AND id=? AND phase='HELD'
				""", SecurityUtils.getUser().getId(), tenant, factory, task, id) == 1, "签发前准备状态已变化");
		return new Delivery("POSTING", selected, null);
	}

	/** 只登记 MES 对同一份选择的原回执。迟到或并发的回执必须与首次保存的一致。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public Posting confirmPosting(Selection sent, Posting posted) {
		String factory = access.requireWrite();
		long tenant = TenantContextHolder.getTenantId();
		long task = Long.parseLong(sent.inspectionId());
		long id = Long.parseLong(sent.caseId());
		require(sent.tenantId().equals(Long.toString(tenant)) && sent.factoryCode().equals(factory)
				&& tasks.parentLocked(task, tenant, factory) != null, "入账回执与当前任务或工厂不符");
		var current = delivery(tenant, factory, task, id);
		require(current.selection().equals(sent) && posted != null && sent.equals(posted.selection()),
				"现场入账回执与原签发实物不符");
		if ("MES_POSTED".equals(current.phase())) {
			require(posted.equals(current.posting()), "本次回执与首次确认的 MES 回执不同");
			return current.posting();
		}
		require("POSTING".equals(current.phase()), "原申请没有待确认的入账签发");
		require(db.update("""
				UPDATE mom_qms.qms_disposition_return_preparation
				SET phase='MES_POSTED',mes_posting=CAST(? AS jsonb),mes_confirmed_at=current_timestamp,updated_at=current_timestamp
				WHERE tenant_id=? AND factory_code=? AND task_id=? AND id=? AND phase='POSTING'
				""", encodePosting(posted), tenant, factory, task, id) == 1, "MES 入账回执未登记");
		return posted;
	}

	/**
	 * @param phase POSTING 表示待核 MES 结果，MES_POSTED 表示已确认实物入账
	 * @param selection 原复核申请指定的报检、处置及库存凭证
	 * @param posting MES 首次入账回执，确认前为空
	 */
	public record Delivery(String phase, Selection selection, Posting posting) {
	}

	/** 先核已登记的 QMS 减量事件。它是可重复投递的办结依据，MES 未应用时原任务继续保全。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public Completion completionBasis(long task, long id) {
		String factory = access.requireWrite();
		long tenant = TenantContextHolder.getTenantId();
		require(tasks.parentLocked(task, tenant, factory) != null, "当前工厂没有原质检任务");
		var originals = db.query("""
				SELECT p.selection,e.fingerprint,r.mes_application_fingerprint,r.mes_released_by
				FROM mom_qms.qms_disposition_return r JOIN mom_qms.qms_disposition_return_preparation p
					ON p.id=r.id AND p.tenant_id=r.tenant_id AND p.factory_code=r.factory_code AND p.task_id=r.task_id
				JOIN mom_qms.qms_inspection_event e ON e.id=r.id AND e.tenant_id=r.tenant_id AND e.factory_code=r.factory_code
					AND e.task_id=r.task_id AND e.event_type='DISP_RETURN' AND e.inspection_type='PROCEDURE'
				WHERE r.tenant_id=? AND r.factory_code=? AND r.task_id=? AND r.id=? AND p.phase='MES_POSTED'
					AND r.status IN ('APPROVED','COMPLETED') AND e.payload::jsonb->>'receiptId'=r.receipt_id::text
					AND e.payload::jsonb->>'mesPostingFingerprint'=encode(sha256(convert_to(p.mes_posting::text,'UTF8')),'hex')
				""", (r, i) -> new Completion(decode(r.getString(1)), r.getString(2), r.getString(3), r.getString(4)),
				tenant, factory, task, id);
		require(originals.size() == 1, "须先按原申请登记正式质量退回");
		return originals.get(0);
	}

	/** 已提交的 MES 终态与本地事件配对后，关闭原批准并释放质检任务的下一笔申请名额。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public Completion finish(long task, long id, Completion reply) {
		var basis = completionBasis(task, id);
		require(reply != null && basis.selection().equals(reply.selection()) && basis.eventFingerprint().equals(reply.eventFingerprint())
				&& reply.applicationFingerprint() != null && reply.applicationFingerprint().matches("[0-9a-f]{64}")
				&& reply.releasedBy() != null && reply.releasedBy().matches("[1-9][0-9]{0,18}"), "MES 解保回执与原申请不符");
		if (basis.applicationFingerprint() != null) {
			require(basis.equals(reply), "并发回执与已办结的原申请不符");
			return basis;
		}
		require(db.update("""
				UPDATE mom_qms.qms_disposition_return SET status='COMPLETED',completed_by=?,completed_at=current_timestamp,
					mes_released_by=?,mes_application_fingerprint=?
				WHERE tenant_id=? AND factory_code=? AND task_id=? AND id=? AND status='APPROVED'
				""", SecurityUtils.getUser().getId(), Long.valueOf(reply.releasedBy()), reply.applicationFingerprint(),
				TenantContextHolder.getTenantId(), basis.selection().factoryCode(), task, id) == 1, "原申请未办结，请核对后恢复");
		return reply;
	}

	private Delivery delivery(long tenant, String factory, long task, long id) {
		var rows = db.query("""
				SELECT phase,selection,mes_posting FROM mom_qms.qms_disposition_return_preparation
				WHERE tenant_id=? AND factory_code=? AND task_id=? AND id=? FOR UPDATE
				""", (r, i) -> new Delivery(r.getString(1), decode(r.getString(2)), decodePosting(r.getString(3))),
				tenant, factory, task, id);
		require(rows.size() == 1, "原任务没有此实物准备");
		var result = rows.get(0);
		var selected = result.selection();
		require(selected != null && Long.toString(tenant).equals(selected.tenantId()) && factory.equals(selected.factoryCode())
				&& Long.toString(task).equals(selected.inspectionId()) && Long.toString(id).equals(selected.caseId()),
				"签发原件与当前租户、工厂或退回申请不符");
		require(("MES_POSTED".equals(result.phase()) == (result.posting() != null))
				&& (result.posting() == null || selected.equals(result.posting().selection())), "已保存的签发状态与实物回执不一致");
		return result;
	}

	private static String encodePosting(Posting value) {
		try {
			return JSON.writeValueAsString(value);
		} catch (JsonProcessingException invalid) {
			throw new CheckedException("实物入账回执无法保存", invalid);
		}
	}

	private static Posting decodePosting(String raw) {
		if (raw == null) {
			return null;
		}
		try {
			return JSON.readValue(raw, Posting.class);
		} catch (JsonProcessingException invalid) {
			throw new CheckedException("已保存的 MES 入账回执无法读取", invalid);
		}
	}

	private Receipt current(long tenant, String factory, long task, long id) {
		var rows = db.query("""
				SELECT phase,selection FROM mom_qms.qms_disposition_return_preparation
				WHERE id=? AND tenant_id=? AND factory_code=? AND task_id=?
				""", (r, i) -> new Receipt(r.getString(1), decode(r.getString(2))), id, tenant, factory, task);
		return rows.isEmpty() ? null : rows.get(0);
	}

	private void move(Receipt old, String next) {
		var s = old.selection();
		require(db.update("""
				UPDATE mom_qms.qms_disposition_return_preparation SET phase=?,updated_at=current_timestamp
				WHERE id=? AND tenant_id=? AND factory_code=? AND task_id=? AND phase=?
				""", next, Long.valueOf(s.caseId()), Long.valueOf(s.tenantId()), s.factoryCode(),
				Long.valueOf(s.inspectionId()), old.phase()) == 1, "实物准备状态已变更，请刷新");
	}

	static String encode(Selection selection) {
		try {
			return JSON.writeValueAsString(selection);
		} catch (JsonProcessingException invalid) {
			throw new CheckedException("放行实物选择无法保存", invalid);
		}
	}

	private static Selection decode(String payload) {
		try {
			return JSON.readValue(payload, Selection.class);
		} catch (JsonProcessingException invalid) {
			throw new CheckedException("放行实物选择原件无效", invalid);
		}
	}
}
