package com.kitex.mom.qms.feign;

import com.kitex.common.core.util.R;
import com.kitex.mom.qms.Constants;
import com.kitex.mom.qms.dto.inspection.QmsOutsourceInspectionDTO.Lookup;
import com.kitex.mom.qms.dto.inspection.QmsOutsourceInspectionDTO.Proof;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.List;

/** 保留原实名令牌，供委外业务沿 WMS 实收流水核对 QMS 实际签发的结果。 */
@FeignClient(contextId = "remoteQmsOutsourceInspection", value = Constants.Name)
public interface RemoteQmsOutsourceInspection {

	/**
	 * @param lookup 同一原仓及待核实收流水
	 * @return 当前人员可核对的已登记凭证，未登记的流水没有凭证
	 */
	@PostMapping("/inspection/purchase/outsource/proofs")
	R<List<Proof>> proofs(@RequestBody Lookup lookup);
}
