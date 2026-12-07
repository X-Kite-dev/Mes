package com.kitex.mom.qms.controller;

import com.kitex.common.core.util.R;
import com.kitex.common.security.annotation.Inner;
import com.kitex.mom.qms.dto.inspection.QmsPieceReworkEpochDTO.Command;
import com.kitex.mom.qms.dto.inspection.QmsPieceReworkEpochDTO.Receipt;
import com.kitex.mom.qms.service.impl.QmsPieceReworkEpochService;

import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** MES 新返工完工的 QMS 内部受理入口。 */
@RestController
@RequestMapping("/qmsReworkOrder")
@RequiredArgsConstructor
public class QmsPieceReworkEpochController {

    private final QmsPieceReworkEpochService epoch;

    /** 验证实际来源后，为该次完工创建独立的复检并返回同号永久收件。 */
    @Inner
    @Operation(summary = "逐件返工重新完工收件")
    @PostMapping("/piece-complete")
    public R<Receipt> completePieceReworkEpoch(@RequestBody Command command) {
        return R.ok(epoch.receive(command));
    }
}
