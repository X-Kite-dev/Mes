package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.dto.MesReportReverseRequestDTO;
import com.kitex.mom.mes.dto.MesTaskReportReverseVO;
import com.kitex.mom.mes.entity.MesReportReverseRequestEntity;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.mapper.MesPieceReworkReturnMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;

/**
 * 返工派工完工前，按异人审批将报工扣回同一原判退库位。
 */
@Service
@RequiredArgsConstructor
public class MesPieceReworkReturnService {
	private static final String NOT_FINISHED_RETURN = "只允许退回尚未完工的返工派工，请核对生产工单和工序状态";

	private final MesPieceReworkReturnMapper returns;
	private final ObjectMapper json;

	/** 根据已核实组织的原报工取证。数据库尚未升级时继续使用既有报工规则。 */
	MesPieceReworkReturnMapper.Context context(MesTaskReportEntity report) {
		if (!returns.installed()) {
			return null;
		}
		return returns.context(report.getTenantId(), report.getFactoryCode(), report.getId());
	}

	/** 仅原审批取证使用可办理资格。真实库存写入仍须同事务计划逆帐。 */
	MesPieceReworkReturnMapper.Context approvalContext(MesTaskReportEntity report) {
		var current = context(report);
		if (current == null || !NOT_FINISHED_RETURN.equals(current.blocker()) || !recallWorksiteReady()) {
			return current;
		}
		var candidate = returns.recallCandidate(report.getTenantId(), report.getFactoryCode(), report.getId());
		if (candidate == null || candidate.phase() == null) {
			return current;
		}
		String blocker = "READY".equals(candidate.phase()) ? null
				: Objects.requireNonNullElse(candidate.blocker(), current.blocker());
		return new MesPieceReworkReturnMapper.Context(current.canonical(), current.originalStockId(),
				current.resultStockId(), current.issueNo(), blocker);
	}

	/** 现场正式开通后才允许新申请。未开通期间沿原有完工拦截。 */
	boolean recallWorksiteReady() {
		return returns.worksiteRecallInstalled() && returns.worksiteRecallReady();
	}

	/** 锁定后的精确资格由冻结函数重新检查，页面查询只是申请候选。 */
	boolean recallCandidate(MesTaskReportEntity report) {
		if (!recallWorksiteReady()) {
			return false;
		}
		var candidate = returns.recallCandidate(report.getTenantId(), report.getFactoryCode(), report.getId());
		return candidate != null && "READY".equals(candidate.phase());
	}

	/** 原 QMS 与 PLAN 写入沿同一冻结审批，失败后必须按完全相同的内容恢复。 */
	MesReportReverseRequestDTO.RecallExecution freezeRecall(MesReportReverseRequestEntity approval,
			String operation, Long actor, String account, String operationFingerprint, String canonical, String reason) {
		String raw = returns.freezeRecall(approval.getTenantId(), approval.getFactoryCode(), approval.getId(), operation,
				actor, account, operationFingerprint, approval.getEvidenceFingerprint(), canonical, reason);
		if (raw == null) {
			throw new CheckedException("未取得原完工撤回审批凭证");
		}
		try {
			return json.readValue(raw, MesReportReverseRequestDTO.RecallExecution.class);
		} catch (JsonProcessingException invalid) {
			throw new CheckedException("原完工撤回审批凭证无法核对，请沿原号恢复", invalid);
		}
	}

	/** 质检已确定推进、撤回从未生效时，按原审批核对原因。无确证保留原号。 */
	String refuseRecall(MesReportReverseRequestEntity approval, String operation, Long actor, String account,
			String fingerprint) {
		return returns.refuseRecall(approval.getTenantId(), approval.getFactoryCode(), approval.getId(), operation,
				actor, account, fingerprint);
	}

	/** 对终端输出原件依据，避免将雪花主键当作 JavaScript 数字。 */
	static MesReportReverseRequestDTO.PieceRework view(MesPieceReworkReturnMapper.Context context) {
		if (context == null) {
			return null;
		}
		return new MesReportReverseRequestDTO.PieceRework(context.canonical(), context.originalStockId().toString(),
				context.resultStockId().toString(), context.issueNo());
	}

	/** 核账信息不改变原申请指纹。缺少本次安装或实际完工证据时保持空。 */
	MesReportReverseRequestDTO.ReworkCompletionEvidence completionEvidence(MesTaskReportEntity report) {
		if (!returns.completionEvidenceInstalled()) {
			return null;
		}
		String original;
		if (returns.epochEvidenceInstalled()) {
			original = returns.epochEvidence(report.getTenantId(), report.getFactoryCode(), report.getId());
		} else if (returns.localRecallInstalled()) {
			original = returns.localRecallEvidence(report.getTenantId(), report.getFactoryCode(), report.getId());
		} else if (returns.recallEvidenceInstalled()) {
			original = returns.recallEvidence(report.getTenantId(), report.getFactoryCode(), report.getId());
		} else {
			original = returns.completionEvidence(report.getTenantId(), report.getFactoryCode(), report.getId());
		}
		if (original == null) {
			return null;
		}
		try {
			return json.readValue(original, MesReportReverseRequestDTO.ReworkCompletionEvidence.class);
		} catch (JsonProcessingException invalid) {
			throw new CheckedException("返工完工回执结构不一致，请核对升级版本", invalid);
		}
	}

	/** 查回本笔撤回授权。旧版及普通冲销仍使用各自的审批合同。 */
	MesPieceReworkReturnMapper.RecallIntent recallIntent(Long tenant, String factory, Long approval) {
		if (!returns.localRecallInstalled()) {
			return null;
		}
		return returns.recallIntent(tenant, factory, approval);
	}

	/** 在任何库存变动前重核异人审批范围和实际退件条码。 */
	void requireAuthorized(MesTaskReportEntity report, MesTaskReportReverseVO command, String operation,
			MesPieceReworkReturnMapper.Context context) {
		var approval = MesReportReverseExecutionAuthority.requireCurrent();
		var scope = approval.scopes.get(report.getId());
		if (scope == null || approval.scopes.size() != 1
				|| !Objects.equals(approval.requestId, command.getReverseRequestBusinessId())
				|| !Objects.equals(approval.evidenceFingerprint, command.getEvidenceFingerprint())
				|| !Objects.equals(scope.getChildReverseRequestId(), operation)) {
			throw new CheckedException("逐件返工原件须通过单笔冲销异人审批退回");
		}
		if (context.blocker() != null) {
			throw new CheckedException(context.blocker());
		}
		if (!Objects.equals(context.canonical(), command.getObservedIdentifier())) {
			throw new CheckedException("退回扫码与原判退件不一致，请确认内部规范码");
		}
	}

	/** 返工产出已按原流水扣回后登记原件入库。审批或报工冲销失败时随原事务回滚。 */
	@Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
	public void post(MesTaskReportEntity report, MesTaskReportReverseVO command, String operation) {
		var approval = MesReportReverseExecutionAuthority.requireCurrent();
		if (returns.post(report.getId(), report.getTenantId(), report.getFactoryCode(), approval.requestId,
				operation, command.getObservedIdentifier(), approval.reviewerCode, IdWorker.getId()) != 1) {
			throw new CheckedException("逐件返工原件入库未登记，本次冲销已回滚");
		}
	}
}
