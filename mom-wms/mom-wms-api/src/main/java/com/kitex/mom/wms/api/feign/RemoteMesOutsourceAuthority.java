package com.kitex.mom.wms.api.feign;

import com.kitex.common.core.util.R;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.Source;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

/** WMS 发起外协前，以原实名读取 MES 当前可发起的正式委外工序。 */
@FeignClient(contextId = "remoteMesOutsourceAuthority", value = "kitex-mom-mes")
public interface RemoteMesOutsourceAuthority {

	/** 以实际仓库和工序主键核对发起资格。仓库不会从调度资源名称猜测。 */
	@GetMapping("/mesOutsource/origins/{operationId}")
	R<Source> read(@PathVariable("operationId") String operationId, @RequestParam("warehouseCode") String warehouseCode);

	/**
	 * @param operationId 已正式发起委外的实际 MES 工序主键
	 * @param warehouseCode 本次实际出库的原外协仓
	 * @return 当前仍可接回的同一原工序依据，冻结单位沿 WMS 原申请核对
	 */
	@GetMapping("/mesOutsource/origins/{operationId}/custody")
	R<Source> handover(@PathVariable("operationId") String operationId,
			@RequestParam("warehouseCode") String warehouseCode);
}
