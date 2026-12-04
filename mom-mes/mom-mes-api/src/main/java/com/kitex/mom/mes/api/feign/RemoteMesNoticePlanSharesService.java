package com.kitex.mom.mes.api.feign;

import com.kitex.common.core.util.R;
import com.kitex.common.feign.annotation.InternalCall;
import com.kitex.mom.mes.Constants;
import com.kitex.mom.mes.dto.MesNoticePlanShares;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

/** 仓库查完原通知权限后，以当前岗位身份核车间已登记的来源计划份额。 */
@FeignClient(contextId = "remoteMesNoticePlanSharesService", value = Constants.Name)
public interface RemoteMesNoticePlanSharesService {

	/** 本次申请的数量由 MES 权威返回。仓库过账与库存量仍由 WMS 核对。 */
	@InternalCall(userTokenRequired = true)
	@PostMapping("/finishedGoodsNotice/internal/planShares")
	R<MesNoticePlanShares.View> read(@RequestBody MesNoticePlanShares.Origin origin);
}
