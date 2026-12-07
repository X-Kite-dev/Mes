package com.kitex.mom.plan.feign;

import com.kitex.common.core.util.R;
import com.kitex.common.feign.annotation.InternalCall;
import com.kitex.mom.Constants;
import com.kitex.mom.plan.dto.PlanPieceReworkRecallDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

/**
 * MES 在原异岗审批和 QMS 撤回复检完成后发起 PLAN 原完工冲减。
 */
@FeignClient(contextId = "remotePlnPieceReworkRecallService", value = Constants.Name)
public interface RemotePlnPieceReworkRecallService {

    @InternalCall(userTokenRequired = true)
    @PostMapping("/mes-piece-rework-recall/internal/compensate")
    R<PlanPieceReworkRecallDTO.Receipt> compensate(@RequestBody PlanPieceReworkRecallDTO.Command command);
}
