package com.kitex.mom.mes.api.feign;

import com.kitex.common.core.util.R;
import com.kitex.common.feign.annotation.InternalCall;
import com.kitex.mom.mes.Constants;
import com.kitex.mom.mes.dto.MesFinishedGoodsReceiptReverseEvent;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * WMS成品实物红冲可靠回写MES的内部契约。
 */
@FeignClient(contextId = "remoteMesFinishedGoodsReceiptReverseService", value = Constants.Name)
public interface RemoteMesFinishedGoodsReceiptReverseService {
    /** WMS 投递箱按冻结的租户和工厂送达已批准的库存红冲。 */
    @InternalCall
    @PostMapping("/finishedGoodsReceiptReverse/internal/receive")
    R<MesFinishedGoodsReceiptReverseEvent.Receipt> receive(
            @RequestBody MesFinishedGoodsReceiptReverseEvent event);

    /** 仓库提交红冲前只读核对实物归属，重试不产生库存或报工动作。 */
    @InternalCall(userTokenRequired = true)
    @PostMapping("/finishedGoodsReceiptReverse/internal/check-sources")
    R<Boolean> checkSources(@RequestBody MesFinishedGoodsReceiptReverseEvent.SourceCheck check);

    /** 后台投递重试先确认 MES 是否已经按原号受理。 */
    @InternalCall
    @GetMapping("/finishedGoodsReceiptReverse/internal/receipt")
    R<MesFinishedGoodsReceiptReverseEvent.Receipt> receipt(@RequestParam("eventId") String eventId);
}
