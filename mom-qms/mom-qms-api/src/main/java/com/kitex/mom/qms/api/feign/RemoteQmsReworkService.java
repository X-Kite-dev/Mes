package com.kitex.mom.qms.api.feign;

import com.kitex.common.core.util.R;
import com.kitex.common.feign.annotation.InternalCall;
import com.kitex.mom.qms.Constants;
import com.kitex.mom.qms.dto.QmsReworkCompletionDTO;
import com.kitex.mom.qms.dto.inspection.QmsPieceReworkEpochDTO;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

@FeignClient(contextId = "remoteQmsReworkService", value = Constants.Name)
public interface RemoteQmsReworkService {
    @InternalCall
    @PostMapping("/qmsReworkOrder/mes-complete")
    R<Long> mesComplete(@RequestBody QmsReworkCompletionDTO command);

    /** 发送 MES 新尝试的永久完工原件，异步重试沿用同一实际报工和版本。 */
    @InternalCall
    @PostMapping("/qmsReworkOrder/piece-complete")
    R<QmsPieceReworkEpochDTO.Receipt> completePieceReworkEpoch(
            @RequestBody QmsPieceReworkEpochDTO.Command command);
}
