package com.kitex.mom.plan.feign;

import com.kitex.common.core.util.R;
import com.kitex.common.feign.annotation.InternalCall;
import com.kitex.mom.Constants;
import com.kitex.mom.plan.dto.PlanPieceReworkSuccessorDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

/** MES 后台按再次完工原件投递本件 PLAN 入账。 */
@FeignClient(contextId = "remotePlnPieceReworkSuccessorService", value = Constants.Name)
public interface RemotePlnPieceReworkSuccessorService {

    /**
     * 本次发送不携带可改写的数量或来源。PLAN 按原件核对并返回对应的首次入账回执。
     */
    @InternalCall
    @PostMapping("/mes-piece-rework-recall/internal/receive-successor")
    R<PlanPieceReworkSuccessorDTO.Receipt> receive(@RequestBody PlanPieceReworkSuccessorDTO.Command command);
}
