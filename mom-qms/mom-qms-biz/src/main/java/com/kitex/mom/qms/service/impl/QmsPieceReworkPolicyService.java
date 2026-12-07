package com.kitex.mom.qms.service.impl;

import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.qms.dto.QmsPieceReworkApproval.Change;
import com.kitex.mom.qms.dto.QmsPieceReworkApproval.Candidate;
import com.kitex.mom.qms.dto.QmsPieceReworkApproval.Policy;
import com.kitex.mom.qms.mapper.QmsPieceReworkApprovalMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static com.kitex.mom.qms.service.impl.QmsInspectionEvidenceChecks.require;

/** 工厂质量负责人维护逐件返工审批规则，NCR 分类岗读取本厂已核验待判实物。 */
@Service
@RequiredArgsConstructor
public class QmsPieceReworkPolicyService {

	private final QmsInspectionHistorySupport access;
	private final QmsPieceReworkApprovalMapper approvals;

	/** 未设置的工序按 MRB 办理。 */
	@Transactional(readOnly = true)
	public List<Policy> list() {
		String factory = access.requireRead();
		require(approvals.installed(), "逐件返工审批配置尚未安装，请执行 V4 第 456 节");
		return approvals.policies(TenantContextHolder.getTenantId(), factory);
	}

	/** 在当前真实工厂保存一条工序规则，要求岗位权限、现行版本和有效工序。 */
	@Transactional(rollbackFor = Exception.class)
	public Policy save(Change change) {
		String factory = access.requireWrite();
		require(approvals.installed(), "逐件返工审批配置尚未安装，请执行 V4 第 456 节");
		require(change != null && change.processCode() != null && !change.processCode().isBlank()
				&& change.processCode().length() <= 100 && change.qualityDirect() != null
				&& change.expectedRevision() != null && change.expectedRevision() >= 0, "请选择有效工序、审批方式及配置版本");
		String actor = SecurityUtils.getUser().getUsername();
		return approvals.save(TenantContextHolder.getTenantId(), factory, change.processCode().strip(),
				change.qualityDirect(), change.expectedRevision(), actor);
	}

	/** 仅供有对应本厂 NCR 分类权限的岗位选择一件已经登记的原实物。 */
	@Transactional(readOnly = true)
	public List<Candidate> candidates(long ncr) {
		String factory = access.requireRead();
		if (!approvals.installed()) {
			return List.of();
		}
		return approvals.candidates(TenantContextHolder.getTenantId(), factory, ncr);
	}
}
