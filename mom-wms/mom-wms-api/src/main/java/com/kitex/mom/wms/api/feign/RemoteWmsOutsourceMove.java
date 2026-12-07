package com.kitex.mom.wms.api.feign;

import com.kitex.common.core.util.R;
import com.kitex.mom.wms.Constants;
import com.kitex.mom.wms.dto.WmsOutsourceMoveDTO.Proof;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

import java.util.List;

/** MES 保留实际岗位身份核对同一委外工序的 WMS 实物出库凭证。 */
@FeignClient(contextId = "remoteWmsOutsourceMove", value = Constants.Name)
public interface RemoteWmsOutsourceMove {

	/**
	 * @param operationId MES 委外工序真实主键
	 * @return 当前人员有权查询的已过账实发及实退凭证
	 */
	@GetMapping("/wmsSpecialMovement/outsourceMoves/by-operation/{operationId}")
	R<List<Proof>> list(@PathVariable("operationId") String operationId);

	/**
	 * @param moveId 已过账的 WMS 实际移动主键
	 * @return 当前人员能核对的唯一原件出库凭证
	 */
	@GetMapping("/wmsSpecialMovement/outsourceMoves/proof/{moveId}")
	R<Proof> proof(@PathVariable("moveId") String moveId);
}
