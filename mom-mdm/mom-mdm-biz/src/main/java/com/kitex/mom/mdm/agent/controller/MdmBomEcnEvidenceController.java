package com.kitex.mom.mdm.agent.controller;

import com.kitex.common.core.util.R;
import com.kitex.common.security.annotation.Inner;
import com.kitex.mom.mdm.agent.dto.MdmBomEcnEvidence;
import com.kitex.mom.mdm.agent.service.MdmBomEcnEvidenceService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 工程变更影响调查的内部只读入口，保留原实名访问令牌及 MDM 业务查看权限。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/agent/bom-ecn")
public class MdmBomEcnEvidenceController {

	private final MdmBomEcnEvidenceService service;

	/**
	 * 读取当前实名工厂的原 ECN 已冻结证据摘要，禁止触发重新扫描或修改原单。
	 *
	 * @param query 原 ECN 主键及调用方核定的工厂
	 * @param factoryHeader 真正随原令牌请求发送的所选工厂头
	 * @return 有界结构化证据
	 */
	@Inner
	@PostMapping("/evidence")
	@PreAuthorize("isAuthenticated() and @pms.hasPermission('mdm_bomEcn_view')")
	public R<MdmBomEcnEvidence> evidence(@Valid @RequestBody MdmBomEcnEvidence.Query query,
			@RequestHeader("factory-code") String factoryHeader) {
		return R.ok(service.read(query, factoryHeader));
	}
}
