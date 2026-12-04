package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.common.security.annotation.Inner;
import com.kitex.mom.mes.dto.MesNoticePlanShares;
import com.kitex.mom.mes.service.impl.MesNoticePlanSharesReader;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 接收仓库已按原仓授权的只读核账请求。 */
@RestController
@RequiredArgsConstructor
public class MesNoticePlanSharesController {

	private final MesNoticePlanSharesReader reader;

	/** 按同一张仓库通知的 MES 原申请读取本笔分摊。 */
	@Inner
	@PostMapping("/finishedGoodsNotice/internal/planShares")
	public R<MesNoticePlanShares.View> read(@RequestBody MesNoticePlanShares.Origin origin) {
		return R.ok(reader.read(origin));
	}
}
