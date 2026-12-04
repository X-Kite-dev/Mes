package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.common.security.annotation.Inner;
import com.kitex.mom.mes.dto.MesUnreceivedNoticeVoid;
import com.kitex.mom.mes.service.impl.MesUnreceivedNoticeService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 仓库原通知作废后的车间占用释放及来源计划确认。 */
@RestController
@RequiredArgsConstructor
public class MesUnreceivedNoticeController {

	private final MesUnreceivedNoticeService service;

	/** 接收仓储已提交的未收货整单作废，同号异单或已红冲均拒绝。 */
	@Inner
	@PostMapping("/finishedGoodsNotice/internal/unreceivedVoid")
	public R<MesUnreceivedNoticeVoid.Receipt> receive(@RequestBody MesUnreceivedNoticeVoid event) {
		return R.ok(service.receive(event));
	}
}
