package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.common.security.annotation.Inner;
import com.kitex.mom.mes.dto.MesDispositionPreparation.Completion;
import com.kitex.mom.mes.dto.MesDispositionPreparation.Posting;
import com.kitex.mom.mes.dto.MesDispositionPreparation.Receipt;
import com.kitex.mom.mes.dto.MesInspectionRevisionExecutionDTO;
import com.kitex.mom.mes.service.impl.MesDispositionPreparationService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** QMS 已复核放行退回的内部现场准备，须同时验证原人员令牌、实际工厂及独立操作签名。 */
@RestController
@RequiredArgsConstructor
public class MesDispositionPreparationController {
	private final MesDispositionPreparationService preparations;

	/** 按已签名的原申请准备或解除实物，返回同一份选择及确切现场状态。 */
	@Inner
	@PostMapping("/mesTask/internal/disposition-return-preparation")
	public R<Receipt> receive(@RequestBody MesInspectionRevisionExecutionDTO command) {
		return R.ok(preparations.receive(command));
	}

	/** QMS 以负向事件指纹确认原申请。返回首次 MES 解保凭证，便于对端断线恢复。 */
	@Inner
	@PostMapping("/mesTask/internal/disposition-return-completion")
	public R<Completion> complete(@RequestBody MesInspectionRevisionExecutionDTO command) {
		return R.ok(preparations.complete(command));
	}

	/** 接收正式入账命令，同一申请返回原库存与待判库存的同一份回执。 */
	@Inner
	@PostMapping("/mesTask/internal/disposition-return-posting")
	public R<Posting> post(@RequestBody MesInspectionRevisionExecutionDTO command) {
		return R.ok(preparations.post(command));
	}
}
