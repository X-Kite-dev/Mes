package com.kitex.mom.qms.service.impl;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.qms.dto.QmsDispositionReturnDTO.*;
import com.kitex.mom.qms.dto.inspection.InspectionProcedureSourceContract;
import com.kitex.mom.qms.dto.inspection.QmsProcedureDispositionContract;
import com.kitex.mom.qms.dto.inspection.QmsProcedureReturnContract;
import com.kitex.mom.qms.entity.QmsInspectionEventEntity;
import com.kitex.mom.qms.entity.QmsInspectionProcedureTaskEntity;
import com.kitex.mom.qms.entity.QmsProcedureDispositionReceiptEntity;
import com.kitex.mom.qms.mapper.QmsDispositionReturnMapper;
import com.kitex.mom.qms.mapper.QmsInspectionRevisionMapper;
import com.kitex.mom.qms.mapper.QmsProcedureDispositionMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;

import static com.kitex.mom.qms.service.impl.QmsInspectionHistorySupport.require;

/** 在原工序质检任务内申请减少指定处置的放行量。复核只形成执行依据，不提前改变生产可用数量。 */
@Service
@RequiredArgsConstructor
public class QmsDispositionReturnService {
	private final QmsDispositionReturnMapper returns;
	private final QmsProcedureDispositionMapper dispositions;
	private final QmsInspectionRevisionMapper revisions;
	private final QmsProcedureDispositionService evidence;
	private final QmsInspectionEventService journal;
	private final QmsInspectionHistorySupport access;

	/** 同一读快照分别分页显示原处置和退回申请。任务停止生产后仍可核对历史。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Page page(Long taskId, long beforeSource, long beforeCase) {
		Scope s = scope(taskId, false);
		require(beforeSource >= 0 && beforeCase >= 0, "翻页位置无效");
		var originals = returns.sources(s.tenant(), s.factory(), taskId, beforeSource);
		var cases = returns.cases(s.tenant(), s.factory(), taskId, beforeCase);
		var chain = journal.originals("PROCEDURE", taskId);
		var head = chain.isEmpty() ? null : chain.get(chain.size() - 1);
		var balances = new HashMap<String, Integer>();
		for (var event : chain) {
			if (QmsProcedureReturnContract.ACTION.equals(event.getEventType())) {
				var fact = QmsInspectionEventDeliveryCodec.raw(event);
				balances.put(fact.get("receiptId").textValue(), fact.get("receiptRemaining").intValue());
			}
		}
		var sources = originals.stream().limit(20)
				.map(row -> source(row, chain, balances.get(row.getId().toString()))).toList();
		return new Page(s.tenant().toString(), s.factory(), taskId.toString(), s.actor().toString(),
				head == null ? null : head.getId().toString(), head == null ? null : head.getFingerprint(),
				sources, originals.size() > 20, cases.stream().limit(20).toList(), cases.size() > 20);
	}

	/** 同一快照核准原回执剩余份额和任务余额，供复核岗位在签字前确认。旧依据仍可驳回。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public PostingBasis postingBasis(Long taskId, Long key) {
		Scope scope = scope(taskId, false);
		var row = read(scope, key);
		require("PENDING_REVIEW".equals(row.status()) || "APPROVED".equals(row.status()), "仅待复核或已批准的申请可核对办理数量");
		var balance = confirm(scope, id(row.receiptId()), id(row.headId()), row.fingerprint(), row.quantity());
		return new PostingBasis(scope.tenant().toString(), scope.factory(), scope.actor().toString(), row.id(),
				row.receiptId(), row.headId(), row.fingerprint(), row.quantity(), balance.receiptRemaining(),
				balance.usableBefore(), balance.usableAfter(), balance.pendingBefore(), balance.pendingAfter(),
				balance.retainedKinds());
	}

	/** 现场人员从原报检读取任务级退回履历；每页在同一快照核实创建来源与当前质量数量。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public ReportHistory reportHistory(Long taskId, String sourceRequestId, long beforeCase) {
		require(beforeCase >= 0, "申请翻页位置无效");
		var source = evidence.reportBasis(taskId, sourceRequestId);
		var cases = returns.cases(TenantContextHolder.getTenantId(), source.basis().factoryCode(), taskId, beforeCase);
		return new ReportHistory(source, cases.stream().limit(20).toList(), cases.size() > 20);
	}

	/** 提交前核定来源与最新连续事件。同一人以相同原号、参数重试，返回原件的当前办理状态。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public Case apply(Long taskId, Apply cmd) {
		Scope s = scope(taskId, true);
		require(cmd != null && cmd.requestKey() != null && cmd.requestKey().matches("[A-Za-z0-9_-]{16,100}"),
				"申请原号无效");
		Long receipt = id(cmd.receiptId()), head = id(cmd.headId());
		String reason = note(cmd.reason());
		require(cmd.quantity() != null && cmd.quantity().signum() > 0, "退回数量必须为正整数");
		int quantity;
		try {
			quantity = cmd.quantity().intValueExact();
		} catch (ArithmeticException invalid) {
			throw new CheckedException("退回数量必须为原检验任务可表示的整数");
		}
		var old = returns.original(s.tenant(), s.factory(), taskId, cmd.requestKey());
		if (old != null) {
			require(old.requestedBy().equals(s.actor().toString()) && old.receiptId().equals(cmd.receiptId())
					&& old.headId().equals(cmd.headId()) && old.fingerprint().equals(cmd.fingerprint())
					&& old.quantity() == quantity && old.reason().equals(reason), "申请原号已用于不同参数或人员");
			return old;
		}
		confirm(s, receipt, head, cmd.fingerprint(), quantity);
		require(returns.active(s.tenant(), s.factory(), taskId) == 0, "该任务已有待复核或待执行的退回申请");
		Long key = IdWorker.getId();
		require(returns.insert(key, s.tenant(), s.factory(), taskId, cmd, receipt, head, reason, s.actor()) == 1,
				"退回申请未保存");
		return read(s, key);
	}

	/** 独立复核人在原任务锁内重读依据。原事件已变化时仍可驳回，但不能批准旧数量。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public Case review(Long taskId, Long key, Review cmd) {
		Scope s = scope(taskId, true);
		var row = read(s, key);
		require(cmd != null && cmd.approved() != null, "请选择复核结论");
		require(!row.requestedBy().equals(s.actor().toString()), "申请人不能复核自己的放行退回");
		String note = note(cmd.note());
		String next = cmd.approved() ? "APPROVED" : "REJECTED";
		if (row.reviewedBy() != null) {
			require(row.reviewedBy().equals(s.actor().toString()) && (next.equals(row.status()) || (cmd.approved() && "COMPLETED".equals(row.status())))
					&& note.equals(row.reviewNote()), "该申请已办理，请重新查看原件");
			return row;
		}
		require("PENDING_REVIEW".equals(row.status()), "该申请当前不能复核");
		if (cmd.approved()) {
			confirm(s, id(row.receiptId()), id(row.headId()), row.fingerprint(), row.quantity());
		}
		require(returns.review(s.tenant(), s.factory(), taskId, key, next, s.actor(), note) == 1, "申请状态已变化");
		return read(s, key);
	}

	/** 执行岗位按已签发并确认的实物回执登记正式质量减量，同号再次办理直接读取原结果。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public Case postQuality(Long taskId, Long key) {
		var scope = scope(taskId, true);
		var row = read(scope, key);
		require(("APPROVED".equals(row.status()) || "COMPLETED".equals(row.status())) && "MES_POSTED".equals(row.preparationPhase()),
				"须先取得已复核原申请的 MES 实物入账回执");
		if (row.qualityReceiptRemaining() != null) {
			return row;
		}
		var balance = confirm(scope, id(row.receiptId()), id(row.headId()), row.fingerprint(), row.quantity());
		var eventId = returns.postQuality(scope.tenant(), scope.factory(), taskId, key, scope.actor(), SecurityUtils.getUser().getUsername());
		require(row.id().equals(eventId), "质量减量事件与原申请不符");
		var posted = read(scope, key);
		require(Objects.equals(posted.qualityReceiptRemaining(), balance.receiptRemaining())
				&& Objects.equals(posted.qualityUsableAfter(), balance.usableAfter())
				&& Objects.equals(posted.qualityPendingAfter(), balance.pendingAfter()), "质量减量与核准余额不符，已回滚");
		return posted;
	}

	/** 未执行的申请可由原申请人撤回，已形成的异岗复核记录继续保留。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public Case withdraw(Long taskId, Long key) {
		Scope s = scope(taskId, true);
		var row = read(s, key);
		require(row.requestedBy().equals(s.actor().toString()), "仅原申请人可撤回");
		if ("WITHDRAWN".equals(row.status())) {
			return row;
		}
		require(returns.withdraw(s.tenant(), s.factory(), taskId, key, s.actor()) == 1, "申请当前不能撤回");
		return read(s, key);
	}

	/** 实物准备须持原任务锁，已复核的处置在最新质量事件和现有可用量下仍须有效。 */
	@Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
	Case approvedForPreparation(QmsInspectionProcedureTaskEntity lockedTask, long key) {
		Scope scope = new Scope(lockedTask.getTenantId(), lockedTask.getFactoryCode(), SecurityUtils.getUser().getId(), lockedTask);
		var row = read(scope, key);
		require("APPROVED".equals(row.status()) && row.reviewedBy() != null && row.dispositionEventId() != null,
				"须先完成原申请的独立复核");
		confirm(scope, id(row.receiptId()), id(row.headId()), row.fingerprint(), row.quantity());
		return row;
	}

	private Case read(Scope s, Long key) {
		var row = returns.byId(s.tenant(), s.factory(), s.task().getId(), key);
		require(row != null, "当前任务没有该退回申请");
		return row;
	}

	/**
	 * 按所选处置回执和任务最新正式事件核算拟退数量。读预览使用一致快照，
	 * 申请、批准及选用实物时由调用方锁住原任务并重新核算。
	 */
	private ReturnBalance confirm(Scope s, Long receipt, Long headId, String fingerprint, int quantity) {
		var task = s.task();
		Long id = task.getId();
		require(task.getSourceRequestId() != null
				&& task.getSourceRequestId().startsWith(InspectionProcedureSourceContract.REQUEST_PREFIX),
				"仅支持有正式来源的工序处置");
		require(dispositions.linkedCases(id, s.tenant(), s.factory()) == 0, "该任务已关联NCR，请沿原案件办理");
		require(revisions.unresolved(s.tenant(), s.factory(), id) == 0, "该任务已有未结束的判定修订");
		var chain = journal.originals("PROCEDURE", id);
		require(!chain.isEmpty(), "缺少任务的正式质检事件");
		var head = chain.get(chain.size() - 1);
		require(headId.equals(head.getId()) && Objects.equals(fingerprint, head.getFingerprint()),
				"处置依据已变化，请重新读取后申请");
		evidence.verifiedSource(task, head);
		require(task.getHandleNum().equals(task.getUsableNum()) && task.getUsableNum() >= quantity && quantity > 0,
				"当前任务可用量不支持本次退回");
		var row = returns.source(s.tenant(), s.factory(), id, receipt);
		require(row != null, "当前任务没有该原处置回执");
		var original = evidence.audit(row);

		// 从最近一次判定之后逐笔核销，同种处置来自不同回执时分别保留余额。
		var portions = new HashMap<String, Integer>();
		var types = new HashMap<String, String>();
		var kinds = new TreeSet<String>();
		int baseline = 0;
		boolean found = false;
		for (var event : chain) {
			var body = QmsInspectionEventDeliveryCodec.raw(event);
			if ("DISPOSITION".equals(event.getEventType())) {
				var positive = QmsProcedureDispositionContract.validateEvent(body);
				String code = positive.body().get("receiptId").textValue();
				require(portions.putIfAbsent(code, positive.quantity()) == null, "原处置重复登记");
				types.put(code, positive.kind());
				if (row.getEventId().equals(event.getId())) {
					require(receipt.toString().equals(code) && positive.quantity() == original.quantity(), "原处置数量不一致");
					found = true;
				}
			} else if (QmsProcedureReturnContract.ACTION.equals(event.getEventType())) {
				String code = body.get("receiptId").textValue();
				Integer previous = portions.get(code);
				int left = body.get("receiptRemaining").intValue();
				require(previous != null && previous - body.get("quantity").intValue() == left, "历史退回与原处置余额不符");
				portions.put(code, left);
			} else {
				found = false;
				portions.clear();
				types.clear();
				kinds.clear();
				var source = body.path("source");
				baseline = source.path("handleNum").asInt(0);
				String prior = source.path("handleResult").asText("");
				if (!prior.isEmpty()) {
					kinds.addAll(List.of(prior.split(",")));
				}
			}
		}
		require(found, "原放行后检验结论已变化，请回原任务核对");
		require(baseline + portions.values().stream().mapToLong(Integer::longValue).sum() == task.getHandleNum(),
				"各处置回执净额与当前任务不符");
		int remaining = portions.get(receipt.toString()) - quantity;
		require(remaining >= 0, "退回数量超出所选原处置剩余量");
		portions.put(receipt.toString(), remaining);
		portions.forEach((code, left) -> {
			if (left > 0) {
				kinds.add(types.get(code));
			}
		});
		int usable = task.getUsableNum();
		int pending = Math.subtractExact(task.getNum(), task.getHandleNum());
		return new ReturnBalance(remaining, usable, usable - quantity, pending, Math.addExact(pending, quantity),
				List.copyOf(kinds));
	}

	/** 所选回执及任务累计在本次退回后的确定结果，用于申请、复核与现场保全前的同一套核算。 */
	private record ReturnBalance(int receiptRemaining, int usableBefore, int usableAfter, int pendingBefore,
			int pendingAfter, List<String> retainedKinds) {
	}

	private Source source(QmsProcedureDispositionReceiptEntity row, List<QmsInspectionEventEntity> chain,
			Integer remaining) {
		var original = evidence.audit(row);
		require(chain.stream().anyMatch(e -> row.getEventId().equals(e.getId())
				&& "DISPOSITION".equals(e.getEventType())), "原处置不在本任务的正式事件链中");
		return new Source(row.getId().toString(), row.getEventId().toString(), row.getRequestId(), original.kind(),
				original.quantity(), remaining == null ? original.quantity() : remaining, original.body().path("handledByName").asText(), row.getCreatedAt().toInstant());
	}

	private Scope scope(Long id, boolean lock) {
		String factory = lock ? access.requireWrite() : access.requireRead();
		Long tenant = TenantContextHolder.getTenantId();
		var task = lock ? dispositions.parentLocked(id, tenant, factory) : dispositions.parent(id, tenant, factory);
		require(task != null, "当前工厂不存在该工序质检任务");
		return new Scope(tenant, factory, SecurityUtils.getUser().getId(), task);
	}

	private static String note(String value) {
		require(value != null && !value.isBlank() && value.strip().length() <= 1000, "办理说明须为1至1000字");
		return value.strip();
	}

	private static Long id(String value) {
		try {
			require(value != null && value.matches("[1-9][0-9]{0,18}"), "原件主键无效");
			return Long.valueOf(value);
		} catch (NumberFormatException e) {
			throw new CheckedException("原件主键超出范围");
		}
	}

	private record Scope(Long tenant, String factory, Long actor, QmsInspectionProcedureTaskEntity task) {
	}
}
