package com.kitex.mom.wms.api.feign;

import com.kitex.common.core.util.R;
import com.kitex.mom.wms.Constants;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.Reconciliation;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/** MES 沿原工序主键读取本实名有权查看的外协账。 */
@FeignClient(contextId = "remoteWmsMesOutsource", value = Constants.Name)
public interface RemoteWmsMesOutsource {

	/** 原仓库验证正式收货、出库、退回和关闭凭证后返回。 */
	@GetMapping("/wmsSpecialMovement/mesOutsource/{operationId}")
	R<Reconciliation> read(@PathVariable("operationId") String operationId);
}
