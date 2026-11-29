package com.kitex.mom.wms.api.feign;

import com.kitex.common.core.util.R;
import com.kitex.common.feign.annotation.InternalCall;
import com.kitex.mom.wms.Constants;
import com.kitex.mom.wms.entity.WmsInNoticeEntity;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

/**
 * 成品入库通知单
 */
@FeignClient(contextId = "remoteProductInNoticeService", value = Constants.Name)
public interface RemoteProductInNoticeService {

    /**
     * 新增入库通知单
     */
    @InternalCall
    @PostMapping("/product/inNotice/internal/fromMes")
    R<Boolean> save(@RequestBody WmsInNoticeEntity wmsInNotice);

    /** 按原 MES 请求号和完整通知明细核对仓库收件，返回 false 表示未找到原件。 */
    @InternalCall
    @PostMapping("/product/inNotice/internal/fromMes/confirm-original")
    R<Boolean> confirmOriginal(@RequestBody WmsInNoticeEntity notice);

}
