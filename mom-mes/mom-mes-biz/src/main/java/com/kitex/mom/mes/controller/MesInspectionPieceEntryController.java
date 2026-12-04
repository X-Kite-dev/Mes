package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.common.security.annotation.Inner;
import com.kitex.mom.mes.dto.MesInspectionPieceEntryDTO.*;
import com.kitex.mom.mes.dto.MesPieceCustody;
import com.kitex.mom.mes.dto.MesReworkPieceSource;
import com.kitex.mom.mes.service.impl.MesInspectionTaskReportService;
import com.kitex.mom.mes.service.impl.MesInspectionPieceEntryService;

import com.kitex.mom.mes.service.impl.MesPieceCustodyService;
import lombok.RequiredArgsConstructor;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** QMS 逐件检验使用的内部生产取证入口。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/inspection-piece-entry/internal")
public class MesInspectionPieceEntryController {
    private final MesInspectionPieceEntryService service;
    private final MesInspectionTaskReportService reports;
    private final MesPieceCustodyService custody;

    @Inner
    @PostMapping("/query")
    public R<View> query(@RequestBody Query query) {
        return R.ok(service.query(query));
    }

    /** 读取原完工对应的返工入站观察。 */
    @Inner
    @PreAuthorize("@pms.hasPermission('procedureTask:show') or @pms.hasPermission('procedureTask:submit')")
    @PostMapping("/rework-observation")
    public R<ReworkObservation> reworkObservation(@RequestBody ReworkQuery query) {
        return R.ok(service.reworkObservation(query));
    }

    /** 仅从 QMS 的原任务及样本取证，不接受计划号或份额作为请求依据。 */
    @Inner
    @PostMapping("/rework-source")
    public R<MesReworkPieceSource.Proof> reworkSource(@RequestBody MesReworkPieceSource.Query query) {
        return R.ok(reports.reworkPieceSource(query));
    }

    /** 供 QMS 办理返工申请时核对已应用判定及原报工库存。 */
    @Inner
    @PostMapping("/rework-stock")
    public R<MesReworkPieceSource.Handover> reworkStock(@RequestBody MesReworkPieceSource.StockQuery query) {
        return R.ok(reports.reworkStock(query));
    }

    /** 按原申请返回保管凭证。 */
    @Inner
    @PreAuthorize("@pms.hasPermission('procedureTask:show')")
    @PostMapping("/custody/read")
    public R<MesPieceCustody.Receipt> custody(@RequestBody MesPieceCustody.Key key) {
        return R.ok(custody.read(key));
    }

    /** 复核原件并占用线边待判库存。 */
    @Inner
    @PreAuthorize("@pms.hasPermission('mes_mesWarehouseLiveStock_edit')")
    @PostMapping("/custody/receive")
    public R<MesPieceCustody.Receipt> receive(@RequestBody MesPieceCustody.Delivery delivery) {
        return R.ok(custody.receive(delivery));
    }

    /** 结束原单件保管，退回后可由质检岗撤回原申请。 */
    @Inner
    @PreAuthorize("@pms.hasPermission('mes_mesWarehouseLiveStock_edit')")
    @PostMapping("/custody/return")
    public R<MesPieceCustody.Receipt> giveBack(@RequestBody MesPieceCustody.Key key) {
        return R.ok(custody.giveBack(key));
    }
}
