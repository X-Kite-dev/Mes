package com.kitex.mom.wms.api.feign;

import com.kitex.common.core.util.R;
import com.kitex.mom.wms.Constants;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.InspectionSource;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

/** QMS 沿同一实名和工厂读取 WMS 真正已收到并隔离的委外加工品。 */
@FeignClient(contextId = "remoteWmsOutsourceInspection", value = Constants.Name)
public interface RemoteWmsOutsourceInspection {

	/**
	 * @param flowId 实际收货流水主键
	 * @return 属于实际原仓、与库存出生同事务登记的唯一检验来源
	 */
	@GetMapping("/wmsSpecialMovement/outsourceInspection/source/{flowId}")
	R<InspectionSource> source(@PathVariable("flowId") String flowId);

	/**
	 * @param billNo 实际收货单号
	 * @return 当前岗位授权的原单实物明细，每条保留自己的隔离库存身份
	 */
	@GetMapping("/wmsSpecialMovement/outsourceInspection/sources")
	R<List<InspectionSource>> sources(@RequestParam("billNo") String billNo);
}
