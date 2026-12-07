package com.kitex.mom.tpm.feign;

import com.kitex.common.core.util.R;
import com.kitex.mom.tpm.Constants;
import com.kitex.mom.tpm.dto.TpmAndonFaultDirectory;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** 使用安灯操作人的原授权读取当前实际工厂的 TPM 故障分类。 */
@FeignClient(contextId = "remoteTpmAndonFaultService", value = Constants.Name)
public interface RemoteTpmAndonFaultService {

	/**
	 * 获取目录，提交安灯时可只读所选原分类。
	 *
	 * @param faultId 可空的 TPM 分类主键
	 * @return TPM 按实际组织核定的目录
	 */
	@GetMapping("/tpmRepairFaultClass/andon-options")
	R<TpmAndonFaultDirectory> directory(@RequestParam(value = "faultId", required = false) Long faultId);
}
