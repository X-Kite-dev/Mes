package com.kitex.mom.mes.api.feign;

import com.kitex.common.core.util.R;
import com.kitex.common.feign.annotation.InternalCall;
import com.kitex.mom.mes.Constants;
import com.kitex.mom.mes.dto.MesUnreceivedNoticeVoid;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

/** WMS 向 MES 交付仓管员已在原仓确认的未收货作废事实。 */
@FeignClient(contextId = "remoteMesUnreceivedNoticeService", value = Constants.Name)
public interface RemoteMesUnreceivedNoticeService {

	/** 原号重投直至 MES 和来源计划均确认，数量和组织必须与原申请一致。 */
	@InternalCall
	@PostMapping("/finishedGoodsNotice/internal/unreceivedVoid")
	R<MesUnreceivedNoticeVoid.Receipt> receive(@RequestBody MesUnreceivedNoticeVoid event);
}
