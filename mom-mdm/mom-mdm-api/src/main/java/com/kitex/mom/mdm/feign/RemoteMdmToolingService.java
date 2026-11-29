package com.kitex.mom.mdm.feign;

import com.kitex.common.core.util.R;
import com.kitex.common.feign.annotation.InternalCall;
import com.kitex.mom.mdm.Constants;
import com.kitex.mom.mdm.dto.MdmToolingAvailabilityQueryDTO;
import com.kitex.mom.mdm.dto.MdmToolingCandidateDTO;
import com.kitex.mom.mdm.dto.MdmSplitToolingUsageDTO;
import com.kitex.mom.mdm.dto.MdmToolingUsageRequestDTO;
import com.kitex.mom.mdm.dto.MdmToolingUsageResultDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.List;

@FeignClient(contextId = "remoteMdmToolingService", value = Constants.Name)
public interface RemoteMdmToolingService {
    @PostMapping("/mdmTooling/availability")
    R<List<MdmToolingCandidateDTO>> availability(@RequestBody MdmToolingAvailabilityQueryDTO query);

    @InternalCall
    @PostMapping("/mdmTooling/life/consume")
    R<List<MdmToolingUsageResultDTO>> consumeLife(@RequestBody MdmToolingUsageRequestDTO request);

    /** 拆派完工按工序只扣一次固定用量，同时按本派工原号登记变动用量。 */
    @InternalCall
    @PostMapping("/mdmTooling/life/settle-split")
    R<MdmSplitToolingUsageDTO.Receipt> settleSplit(@RequestBody MdmSplitToolingUsageDTO request);

    /** 查询当前组织、工序及冻结实物的固定扣减是否已入账。 */
    @InternalCall
    @PostMapping("/mdmTooling/life/split-fixed-paid")
    R<Boolean> splitFixedPaid(@RequestBody MdmSplitToolingUsageDTO request);
}
