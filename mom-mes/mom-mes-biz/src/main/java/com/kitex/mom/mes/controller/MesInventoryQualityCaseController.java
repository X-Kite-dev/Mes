package com.kitex.mom.mes.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.kitex.common.core.util.R;
import com.kitex.common.security.annotation.Inner;
import com.kitex.mom.mes.dto.MesCaseDispositionCommand;
import com.kitex.mom.mes.dto.MesRemovedComponentReceipt;
import com.kitex.mom.mes.entity.MesCaseDispositionReceiptEntity;
import com.kitex.mom.mes.entity.MesInventoryQualityCaseEntity;
import com.kitex.mom.mes.service.impl.MesCaseDispositionService;
import com.kitex.mom.mes.service.impl.MesRemovedComponentReceiptService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/mesInventoryQualityCase/internal")
public class MesInventoryQualityCaseController {
    private final MesCaseDispositionService service;
    private final MesRemovedComponentReceiptService removedComponents;

    /** 通过 QMS 的原人员令牌核对实际拆下的双码。 */
    @Inner
    @PostMapping("/removed-component/preview")
    @PreAuthorize("@pms.hasPermission('bad:add','bad:mes:execute','bad:verify','bad:sync')")
    public R<JsonNode> previewRemovedComponent(@RequestBody MesRemovedComponentReceipt.Scan scan) {
        return R.ok(removedComponents.preview(scan));
    }

    /** 以同一个质检员权限登记实际收到的旧件，并返回原凭证。 */
    @Inner
    @PostMapping("/removed-component/receive")
    @PreAuthorize("@pms.hasPermission('bad:add')")
    public R<JsonNode> receiveRemovedComponent(@RequestBody MesRemovedComponentReceipt.Confirm command) {
        return R.ok(removedComponents.receive(command));
    }

    /** 为已实际接收的原件产生同一个MES隔离案件，供原QMS登记使用。 */
    @Inner
    @PostMapping("/removed-component/open-quality")
    @PreAuthorize("@pms.hasPermission('bad:add')")
    public R<JsonNode> openRemovedComponentQuality(@RequestBody MesRemovedComponentReceipt.Confirm command) {
        return R.ok(removedComponents.openQualityCase(command));
    }

    @Inner
    @PostMapping("/receipt-read")
    public R<com.kitex.mom.mes.dto.MesCaseReceiptBundle> read(@RequestBody com.kitex.mom.mes.dto.MesCaseReceiptRead request) {
        return R.ok(service.readSigned(request));
    }

    @Inner
    @GetMapping("/receipt-chain/{caseId}/{ncrId}/{detailId}/{decisionKey}")
    public R<com.kitex.mom.mes.dto.MesCaseReceiptBundle> chain(@PathVariable Long caseId, @PathVariable Long ncrId, @PathVariable Long detailId, @PathVariable String decisionKey) {
        return R.ok(service.chain(caseId, ncrId, detailId, decisionKey));
    }

    @Inner
    @GetMapping("/{id}")
    public R<MesInventoryQualityCaseEntity> source(@PathVariable Long id) {
        return R.ok(service.source(id));
    }

    @Inner
    @PostMapping("/disposition")
    @PreAuthorize("@pms.hasPermission(#command.stage == 'EXECUTE' ? 'bad:mes:execute' : 'bad:verify')")
    public R<MesCaseDispositionReceiptEntity> execute(@RequestBody MesCaseDispositionCommand command) {
        return R.ok(service.execute(command));
    }

    @Inner
    @GetMapping("/disposition/{detailId}/{decisionKey}")
    public R<MesCaseDispositionReceiptEntity> latest(@PathVariable Long detailId, @PathVariable String decisionKey) {
        return R.ok(service.latest(detailId, decisionKey));
    }
}
