package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesOutsourceCustodyDTO.Accepted;
import com.kitex.mom.mes.dto.MesOutsourceCustodyDTO.Receive;
import com.kitex.mom.mes.dto.MesOutsourceCustodyDTO.Row;
import com.kitex.mom.mes.dto.MesOutsourceCustodyDTO.Site;
import com.kitex.mom.mes.service.impl.MesOutsourceCustodyService;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** MES 原委外工序实际实物回接。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesOutsource/custody")
@Tag(name = "委外实物签收")
public class MesOutsourceCustodyController {

	private final MesOutsourceCustodyService custody;

	/** 逐笔比对仓库已发的真实原件与 MES 原签收。 */
	@GetMapping("/operations/{operationCode}")
	@PreAuthorize("@pms.hasPermission('mes_materialReceipt_view', 'mes_materialReceipt_receive')")
	public R<List<Row>> movements(@PathVariable("operationCode") String operationCode) {
		return R.ok(custody.movements(operationCode));
	}

	/** 按真实工厂和冻结工序允许范围读取签收工位。 */
	@GetMapping("/sites/{operationCode}")
	@PreAuthorize("@pms.hasPermission('mes_materialReceipt_view', 'mes_materialReceipt_receive')")
	public R<List<Site>> sites(@PathVariable("operationCode") String operationCode) {
		return R.ok(custody.sites(operationCode));
	}

	/** 实际收取当前原件，沿用持续的源身份和数量。 */
	@PostMapping("/receive")
	@PreAuthorize("@pms.hasPermission('mes_materialReceipt_receive')")
	public R<Accepted> receive(@RequestBody Receive command) {
		return R.ok(custody.receive(command));
	}
}
