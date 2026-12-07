package com.kitex.mom.mes.controller;

import com.kitex.common.core.util.R;
import com.kitex.mom.mes.dto.MesPhysicalTransformReleasedSourceDTO.ArrangeOptions;
import com.kitex.mom.mes.dto.MesPhysicalTransformSourceBundleDTO;
import com.kitex.mom.mes.service.impl.MesPhysicalTransformReleasedSourceService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 已放行实物再次转换的精确取证与目标派工选择，正式操作沿现有原号接口。
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/mesPhysicalTransform/released-source")
@PreAuthorize("@pms.hasPermission('mes_physicalTransform_operate')")
public class MesPhysicalTransformReleasedSourceController {

	private final MesPhysicalTransformReleasedSourceService sources;

	/**
	 * 按实际库存及目标派工读取一次短锁内的原来源观察。
	 */
	@GetMapping
	@Operation(summary = "核对放行实物及目标派工冻结工程")
	public R<MesPhysicalTransformSourceBundleDTO> observe(@RequestParam String stockId,
			@RequestParam String targetArrangeId) {
		return R.ok(sources.observe(stockId, targetArrangeId));
	}

	/**
	 * 按放行实物的身份及计量查可用目标派工，工站可带当前实际工位精确定位。
	 */
	@GetMapping("/arranges")
	@Operation(summary = "查找放行实物再次转换的目标派工")
	public R<ArrangeOptions> arranges(@RequestParam String stockId, @RequestParam(required = false) String keyword,
			@RequestParam(defaultValue = "1") int page, @RequestParam(required = false) String targetArrangeId,
			@RequestParam(required = false) String worksiteCode) {
		return R.ok(sources.candidates(stockId, keyword, page, targetArrangeId, worksiteCode));
	}
}
