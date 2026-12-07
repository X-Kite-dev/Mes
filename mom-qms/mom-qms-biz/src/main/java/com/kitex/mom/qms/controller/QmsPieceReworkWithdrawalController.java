package com.kitex.mom.qms.controller;

import com.kitex.common.core.util.R;
import com.kitex.common.security.annotation.Inner;
import com.kitex.mom.qms.dto.inspection.QmsPieceReworkWithdrawalDTO;
import com.kitex.mom.qms.service.impl.QmsPieceReworkWithdrawalService;

import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** MES 已批准逐件返工复检撤回的 QMS 内部入口。 */
@RestController
@RequestMapping("/inspection/procedure/task/internal")
@RequiredArgsConstructor
public class QmsPieceReworkWithdrawalController {

    private final QmsPieceReworkWithdrawalService withdrawal;

    /** 核对原人员令牌及 MES 审批事实，执行撤回或读取同一原请求的永久回执。 */
    @Inner
    @Operation(summary = "已审批的逐件返工复检撤回")
    @PostMapping("/piece-rework-withdrawal")
    public R<QmsPieceReworkWithdrawalDTO.Receipt> withdrawPieceReworkReinspection(
            @RequestBody QmsPieceReworkWithdrawalDTO.Command command) {
        return R.ok(withdrawal.withdraw(command));
    }
}
