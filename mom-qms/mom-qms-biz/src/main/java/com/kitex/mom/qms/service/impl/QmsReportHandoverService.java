package com.kitex.mom.qms.service.impl;

import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.api.feign.RemoteMesTaskService;
import com.kitex.mom.mes.dto.MesDispatchReportOutputDTO.HandoverSource;
import com.kitex.mom.qms.dto.QmsReportHandover.*;
import com.kitex.mom.qms.dto.inspection.InspectionProcedureSourceContract;
import com.kitex.mom.qms.entity.QmsInspectionProcedureTaskEntity;
import com.kitex.mom.qms.mapper.QmsProcedureDispositionMapper;
import com.kitex.mom.qms.mapper.QmsReportHandoverMapper;
import com.kitex.mom.qms.mapper.QmsReportHandoverMapper.Scope;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

import static com.kitex.mom.qms.service.impl.QmsInspectionHistorySupport.require;

/** 工序检验实物交接。检验任务锁串行化各班次的分次交接、撤回与任务状态变更。 */
@Service
@RequiredArgsConstructor
public class QmsReportHandoverService {
	private final QmsInspectionHistorySupport access;
	private final QmsInspectionBasisService bases;
	private final QmsProcedureDispositionMapper parents;
	private final QmsReportHandoverMapper ledger;
	private final RemoteMesTaskService mes;

	/** 按原报工查看交接和撤回记录，翻页仍展示整批及本报工累计实收。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public View view(long taskId, long arrange, long report, long record, String request, int before) {
		var scope = scope(access.requireRead(), taskId, arrange, report, record, request);
		require(before >= 0, "交接流水翻页位置无效");
		var task = parent(scope, request, false);
		var sums = ledger.totals(scope);
		String unit = sums.version() == 0 ? frozenUnit(task) : sums.unit();
		Integer limit = 0;
		if (sums.version() == 0) {
			var source = readSource(scope, arrange, record, task);
			limit = available(task, sums, unit, source);
		} else {
			requireOrigin(scope, arrange, record, request);
			if (open(task)) {
				try {
					limit = available(task, sums, unit, readSource(scope, arrange, record, task));
				} catch (RuntimeException unavailable) {
					// 已登记实物可沿本地原件查询和退回。生产原件缺失期间不可展示可新增的数量。
					limit = null;
				}
			}
		}
		var entries = ledger.entries(scope, arrange, record, before);
		Integer next = entries.size() > 20 ? entries.get(19).version() : null;
		var page = entries.subList(0, Math.min(20, entries.size()));
		List<ReturnReceipt> receipts = null;
		if (ledger.returnReceiptsInstalled()) {
			receipts = page.isEmpty() ? List.of() : ledger.returnReceipts(scope, page.get(page.size() - 1).version(),
					page.get(0).version());
		}
		return new View(Long.toString(scope.tenant()), scope.factory(), Long.toString(taskId), Long.toString(arrange),
				Long.toString(report), Long.toString(record), request, unit, sums.version(), sums.received(),
				sums.batchReceived(), task.getNum(), limit, limit != null && limit > 0,
				waiting(task) && sums.received() > 0, page, receipts, next);
	}

	/** 同一报工的流水序号和独立请求号共同标识一次点交。重投先核对原人、动作、单位及数量，再返回已登记的原流水。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public Entry submit(long taskId, long arrange, long report, long record, Command cmd) {
		require(cmd != null && cmd.requestId() != null && cmd.requestId().matches("[a-zA-Z0-9_-]{16,80}")
				&& cmd.expectedVersion() != null && cmd.expectedVersion() >= 0
				&& cmd.expectedVersion() < Integer.MAX_VALUE && cmd.quantity() != null && cmd.quantity() > 0
				&& cmd.unit() != null && !cmd.unit().isBlank() && cmd.unit().length() <= 40,
				"请核对交接序号、正整数实物数量及原单位");
		String reason = cmd.reason() == null ? "" : cmd.reason().strip();
		require(reason.length() <= 300 && (cmd.originalVersion() == null || cmd.originalVersion() > 0 && !reason.isEmpty()),
				"撤回须选择原交接并填写原因，备注最多300字");
		var s = scope(access.requireWrite(), taskId, arrange, report, record, cmd.sourceRequestId());
		var task = parent(s, cmd.sourceRequestId(), true);
		requireOrigin(s, arrange, record, cmd.sourceRequestId());
		long actor = SecurityUtils.getUser().getId();
		int version = cmd.expectedVersion() + 1;
		var existing = ledger.entry(s, arrange, record, version);
		if (existing != null) {
			require(existing.requestId().equals(cmd.requestId()) && existing.actorId().equals(Long.toString(actor)) && existing.quantity() == cmd.quantity()
					&& cmd.unit().equals(existing.unit()) && Objects.equals(cmd.originalVersion(), existing.originalVersion())
					&& reason.equals(existing.reason()), "该序号已有其他交接，请刷新原报工并核对");
			return existing;
		}
		var sums = ledger.totals(s);
		require(sums.version() == cmd.expectedVersion(), "该报工交接已经变化，请刷新后核对");
		BigDecimal effective = null;
		BigDecimal pending = null;
		String fingerprint = null;
		if (cmd.originalVersion() == null) {
			require(open(task), "当前任务已经判定或关闭，无法新增交接");
			require(cmd.unit().equals(frozenUnit(task)), "交接单位与质检原生产依据不一致");
			var source = readSource(s, arrange, record, task);
			var b = source.report().balance();
			require(source.awaiting() && cmd.unit().equals(b.unit()), "MES 报工已无待判产出或生产单位不同");
			effective = new BigDecimal(b.effective());
			pending = new BigDecimal(b.pending());
			require(cmd.quantity() <= available(task, sums, cmd.unit(), source), "实送数量超过原报工或本检验批可交接数量");
			fingerprint = source.evidenceFingerprint();
		} else {
			require(waiting(task), "检验已开始，实物不能按未检交接撤回");
			var original = ledger.entry(s, arrange, record, cmd.originalVersion());
			require(original != null && original.remaining() != null && original.remaining() >= cmd.quantity()
					&& cmd.unit().equals(original.unit()), "数量超过所选原交接剩余数量或单位不符");
		}
		require(ledger.insert(s, arrange, record, cmd, task.getLabelType(), actor, reason, effective, pending, fingerprint,
				task.getSourceRequestFingerprint()) == 1, "交接流水未写入");
		var receipt = ledger.entry(s, arrange, record, version);
		require(receipt != null, "未能回读本次交接凭证");
		return receipt;
	}

	/**
	 * 车间对一笔已实际退回的实物签收。完整退件的请求号、数量及单位作为重试合同；
	 * 原件已成立，后续检验状态变更不妨碍核回执。签收本身不扣报工或改动库存。
	 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public ReturnReceipt signReturn(long taskId, long arrange, long report, long record, int version, ReturnCommand cmd) {
		require(cmd != null && version > 0 && cmd.quantity() != null && cmd.quantity() > 0,
				"请选择实际收到的退件并核对数量");
		var s = scope(access.requireWrite(), taskId, arrange, report, record, cmd.sourceRequestId());
		require(ledger.returnReceiptsInstalled(), "车间签收账尚未安装，请核对 V4 第441节");
		parent(s, cmd.sourceRequestId(), true);
		requireOrigin(s, arrange, record, cmd.sourceRequestId());
		var original = ledger.entry(s, arrange, record, version);
		require(original != null && original.originalVersion() != null
				&& original.requestId().equals(cmd.withdrawalRequestId()) && original.quantity() == cmd.quantity()
				&& original.unit().equals(cmd.unit()), "原退件流水、数量或单位不一致");
		long actor = SecurityUtils.getUser().getId();
		require(!original.actorId().equals(Long.toString(actor)), "退件人与车间签收人须为两人");
		var signed = ledger.returnReceipts(s, version, version);
		if (!signed.isEmpty()) {
			require(signed.get(0).receiverId().equals(Long.toString(actor)), "该退件已由其他人员签收，请刷新核对");
			return signed.get(0);
		}
		require(ledger.signReturn(s, version, actor) == 1, "车间签收未登记");
		var saved = ledger.returnReceipts(s, version, version);
		require(saved.size() == 1, "未能回读车间签收凭证");
		return saved.get(0);
	}

	private Scope scope(String factory, long task, long arrange, long report, long record, String request) {
		require(task > 0 && arrange > 0 && report > 0 && record > 0 && request != null
				&& request.startsWith(InspectionProcedureSourceContract.REQUEST_PREFIX) && request.length() <= 200,
				"缺少原报工或正式报检号");
		require(ledger.installed(), "实物交接账尚未安装，请核对 V4 第440节");
		return new Scope(TenantContextHolder.getTenantId(), factory, task, report);
	}

	private QmsInspectionProcedureTaskEntity parent(Scope s, String request, boolean lock) {
		var task = lock ? parents.parentLocked(s.task(), s.tenant(), s.factory()) : parents.parent(s.task(), s.tenant(), s.factory());
		require(task != null && request.equals(task.getSourceRequestId()) && task.getNum() != null && task.getNum() > 0,
				"当前工厂检验任务与原报检不一致");
		return task;
	}

	private void requireOrigin(Scope s, long arrange, long record, String request) {
		require(ledger.mismatches(s, arrange, record, request) == 0, "交接凭证与入口派工或报检不一致");
	}

	/** QMS 只采用本任务创建时核验的生产依据，同名物料的当前主档不决定历史单位。 */
	private String frozenUnit(QmsInspectionProcedureTaskEntity task) {
		var original = bases.authorizedView("PROCEDURE", task.getId()).original();
		var proof = original == null ? null : original.productionContext();
		return proof != null && Objects.equals(task.getSourceRequestFingerprint(), proof.commandFingerprint())
				? proof.quantityUnit() : null;
	}

	/** 以实际人员的 MES 读权限查原件，并逐项核对组织、派工、报工、物料和报检请求。 */
	private HandoverSource readSource(Scope s, long arrange, long record, QmsInspectionProcedureTaskEntity task) {
		var reply = mes.handoverSource(Long.toString(arrange), Long.toString(s.report()));
		require(reply != null && reply.isOk() && reply.getData() != null, "MES 原报工暂未核实，请重新读取原单");
		var source = reply.getData();
		var origin = source.origin();
		require(origin != null && Long.toString(s.tenant()).equals(origin.tenantId()) && s.factory().equals(origin.factoryCode())
				&& Long.toString(arrange).equals(origin.arrangeId()) && Long.toString(s.report()).equals(origin.reportId())
				&& Objects.equals(task.getOrderNo(), origin.taskCode()) && Objects.equals(task.getSourceTaskCode(), origin.operationCode())
				&& origin.inspections() != null && origin.inspections().stream().filter(i -> Long.toString(record).equals(i.recordId())
						&& Long.toString(s.task()).equals(i.inspectionId()) && task.getSourceRequestId().equals(i.sourceRequestId())
						&& Objects.equals(task.getLabelType(), i.stage())).count() == 1
				&& source.report() != null && Objects.equals(task.getMatCode(), source.report().materialCode())
				&& source.report().balance() != null && origin.reportId().equals(source.report().balance().reportId())
				&& source.evidenceFingerprint() != null && source.evidenceFingerprint().matches("[0-9a-f]{64}"),
				"原报工与本次检验的物料、工序、阶段或报检号不一致");
		return source;
	}

	/** 只能点交尚能由原报工及整批双向证明的数量；抽样值及其他班次余量均不计入。 */
	private int available(QmsInspectionProcedureTaskEntity task, QmsReportHandoverMapper.Totals sums, String unit,
			HandoverSource source) {
		var balance = source.report().balance();
		if (!open(task) || !source.awaiting() || unit == null || !unit.equals(balance.unit())) {
			return 0;
		}
		var available = new BigDecimal(balance.effective()).min(new BigDecimal(balance.pending()))
				.subtract(BigDecimal.valueOf(sums.received()))
				.min(BigDecimal.valueOf((long) task.getNum() - sums.batchReceived())).max(BigDecimal.ZERO);
		// QMS 以整件登记交接，余量中的不足一件不可用于本次输入，原产量始终保持原精度。
		return available.setScale(0, java.math.RoundingMode.DOWN).intValueExact();
	}

	private boolean open(QmsInspectionProcedureTaskEntity task) {
		return (waiting(task) || "RUNNING".equals(task.getStatus())) && (task.getResult() == null || task.getResult().isBlank());
	}

	private boolean waiting(QmsInspectionProcedureTaskEntity task) {
		return "WAIT".equals(task.getStatus()) && (task.getResult() == null || task.getResult().isBlank());
	}
}
