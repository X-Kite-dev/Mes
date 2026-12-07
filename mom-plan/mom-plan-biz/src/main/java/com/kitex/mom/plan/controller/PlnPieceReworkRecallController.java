package com.kitex.mom.plan.controller;

import com.kitex.common.core.util.R;
import com.kitex.common.security.annotation.Inner;
import com.kitex.mom.plan.dto.PlanPieceReworkRecallDTO;
import com.kitex.mom.plan.dto.PlanPieceReworkSuccessorDTO;
import com.kitex.mom.plan.service.impl.PlnPieceReworkRecallService;
import com.kitex.mom.plan.service.impl.PlnPieceReworkSuccessorService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 逐件返工完工撤回的 PLAN 内部受控入口。
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mes-piece-rework-recall/internal")
public class PlnPieceReworkRecallController {

    private final PlnPieceReworkRecallService recalls;
    private final PlnPieceReworkSuccessorService successors;

    @Inner
    @PreAuthorize("@pms.hasPermission('mesTaskReportReverse:review')")
    @PostMapping("/compensate")
    public R<PlanPieceReworkRecallDTO.Receipt> compensate(@Valid @RequestBody PlanPieceReworkRecallDTO.Command command) {
        return R.ok(recalls.compensate(command));
    }

    /** 接收由 MES 生产事务保存的再次完工原件，返回本次单件的正向计划回执。 */
    @Inner
    @PostMapping("/receive-successor")
    public R<PlanPieceReworkSuccessorDTO.Receipt> receiveSuccessor(
            @Valid @RequestBody PlanPieceReworkSuccessorDTO.Command command) {
        return R.ok(successors.receive(command));
    }
}
