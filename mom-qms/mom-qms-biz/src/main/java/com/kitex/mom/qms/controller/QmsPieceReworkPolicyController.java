package com.kitex.mom.qms.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.qms.dto.QmsPieceReworkApproval.Candidate;
import com.kitex.mom.qms.dto.QmsPieceReworkApproval.Change;
import com.kitex.mom.qms.dto.QmsPieceReworkApproval.Policy;
import com.kitex.mom.qms.service.impl.QmsPieceReworkPolicyService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 工厂逐件返工审批配置和 NCR 判定用的原实物候选。 */
@RestController
@RequiredArgsConstructor
public class QmsPieceReworkPolicyController {

	private final QmsPieceReworkPolicyService service;

	/** 查询当前工厂已设置的工序。 */
	@GetMapping("/standard/piece-rework-approval")
	@PreAuthorize("@pms.hasPermission('standard:edit')")
	public R<List<Policy>> policies() {
		return R.ok(service.list());
	}

	/** 质量标准维护岗按正常工序主数据有版本地启用或停用直接审批。 */
	@PutMapping("/standard/piece-rework-approval")
	@PreAuthorize("@pms.hasPermission('standard:edit')")
	public R<Policy> save(@RequestBody Change change) {
		return R.ok(service.save(change));
	}

	/** 查看能进入当前不合格品单的单件返工申请。 */
	@GetMapping("/bad/{ncr}/piece-rework-candidates")
	@PreAuthorize("@pms.hasPermission('bad:judge')")
	public R<List<Candidate>> candidates(@PathVariable long ncr) {
		return R.ok(service.candidates(ncr));
	}
}
