package com.kitex.mom.qms.service.impl;

import com.kitex.mom.qms.dto.inspection.QmsProcedureDispositionContract;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.api.feign.RemoteMesTaskService;
import com.kitex.mom.mes.dto.MesDispositionPreparation;
import com.kitex.mom.mes.dto.MesDispositionPreparation.Completion;
import com.kitex.mom.mes.dto.MesDispositionPreparation.Posting;
import com.kitex.mom.mes.dto.MesDispositionPreparation.Receipt;
import com.kitex.mom.mes.dto.MesDispositionPreparation.Selection;
import com.kitex.mom.mes.dto.MesInspectionRevisionExecutionDTO;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

/** 在 QMS 事务提交后投递原申请的保全、解除或实物退回。用 MES 原回执确认每一步的执行结果。 */
@Service
@RequiredArgsConstructor
public class QmsDispositionPreparationService {
	private final QmsDispositionPreparationLedger ledger;
	private final RemoteMesTaskService mes;
	@Value("${mom.qms-inspection-revision.delivery-secret:}")
	private String secret;

	/** 首次办理和人工续办共用原申请。失败时本地保留阶段，现场人员可按该申请重试或取消。 */
	public Receipt send(long task, long id, Long proof, boolean cancel) {
		requireSecret();
		var pending = ledger.begin(task, id, proof, cancel);
		if ("HELD".equals(pending.phase()) || "CANCELED".equals(pending.phase())) {
			return pending;
		}
		String action = cancel ? MesDispositionPreparation.CANCEL : MesDispositionPreparation.RESERVE;
		var command = signed(action, pending.selection());
		var response = mes.prepareDispositionReturn(command);
		if (response == null || !response.isOk() || response.getData() == null) {
			throw new CheckedException(response != null && response.getMsg() != null
					? response.getMsg() : "MES 回执待核，请在原申请恢复");
		}
		return ledger.acknowledge(pending, response.getData());
	}

	/**
	 * 供质量退回执行编排首次签发。意向须在远端调用前独立提交，不能在外层事务内发送。
	 * 远端结果未知时保留 POSTING，后续沿同一申请恢复。
	 */
	@PreAuthorize("@pms.hasPermission('procedureTask:revision:execute') and @pms.hasPermission('mesInspectionGenRecord:show')"
			+ " and @pms.hasPermission('mesTaskReport:show') and @pms.hasPermission('mes_mesWarehouseLiveStock_view')")
	@Transactional(propagation = Propagation.NEVER)
	public Posting issuePosting(long task, long id) {
		return dispatchPosting(task, id, true);
	}

	/** 执行岗恢复已经签发的实物动作。已确认的申请直接读取本地保存的首次回执。 */
	@Transactional(propagation = Propagation.NEVER)
	public Posting recoverPosting(long task, long id) {
		return dispatchPosting(task, id, false);
	}

	private Posting dispatchPosting(long task, long id, boolean allowIssue) {
		if (allowIssue) {
			requireSecret();
		}
		var delivery = ledger.beginPosting(task, id, allowIssue);
		if (delivery.posting() != null) {
			return delivery.posting();
		}
		if (!allowIssue) {
			requireSecret();
		}
		var response = mes.postDispositionReturn(signed(MesDispositionPreparation.POST, delivery.selection()));
		if (response == null || !response.isOk() || response.getData() == null) {
			throw new CheckedException(response != null && response.getMsg() != null
					? response.getMsg() : "实物入账回执待核，请按原退回申请恢复");
		}
		return ledger.confirmPosting(delivery.selection(), response.getData());
	}

	/** 原申请办结与断线续办共用同一入口。MES 先确认并释放，QMS 收妥回执后再接纳下一笔退回。 */
	@Transactional(propagation = Propagation.NEVER)
	public Completion complete(long task, long id) {
		var basis = ledger.completionBasis(task, id);
		if (basis.applicationFingerprint() != null) {
			return basis;
		}
		requireSecret();
		var command = signed(MesDispositionPreparation.COMPLETE, basis.selection(), basis.eventFingerprint());
		var response = mes.completeDispositionReturn(command);
		if (response == null || !response.isOk() || response.getData() == null) {
			throw new CheckedException(response != null && response.getMsg() != null
					? response.getMsg() : "MES 解保回执待核，请在原申请继续办结");
		}
		return ledger.finish(task, id, response.getData());
	}

	/** 每次投递重新签名并传递当前执行人，动作、申请号及实物原文均参与验证。 */
	private MesInspectionRevisionExecutionDTO signed(String action, Selection selection) {
		return signed(action, selection, null);
	}

	private MesInspectionRevisionExecutionDTO signed(String action, Selection selection, String eventFingerprint) {
		String raw = QmsDispositionPreparationLedger.encode(selection);
		var command = new MesInspectionRevisionExecutionDTO()
				.setOperation(action)
				.setRequestId(Long.valueOf(selection.caseId()))
				.setTenantId(Long.valueOf(selection.tenantId()))
				.setFactoryCode(selection.factoryCode())
				.setOutcomeFingerprint(eventFingerprint)
				.setIntent(raw)
				.setIntentFingerprint(QmsProcedureDispositionContract.hash(raw))
				.setOutcome(SecurityUtils.getUser().getId().toString())
				.setIssuedAt(Instant.now().getEpochSecond())
				.setNonce(UUID.randomUUID().toString());
		command.setSignature(command.sign(secret));
		return command;
	}

	private void requireSecret() {
		if (secret == null || secret.length() < 32) {
			throw new CheckedException("请先配置质检修订投递密钥");
		}
	}
}
