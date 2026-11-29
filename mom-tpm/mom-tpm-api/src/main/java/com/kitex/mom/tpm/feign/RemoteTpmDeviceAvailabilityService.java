package com.kitex.mom.tpm.feign;

import com.kitex.common.core.util.R;
import com.kitex.common.feign.annotation.InternalCall;
import com.kitex.mom.tpm.Constants;
import com.kitex.mom.tpm.dto.TpmDeviceAvailabilityQueryDTO;
import com.kitex.mom.tpm.dto.TpmDeviceExecutionStatusDTO;
import com.kitex.mom.tpm.dto.TpmDeviceUnavailableWindowDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

@FeignClient(contextId = "remoteTpmDeviceAvailabilityService", value = Constants.Name)
public interface RemoteTpmDeviceAvailabilityService {

    @PostMapping("/tpmDeviceAvailability/windows")
    R<List<TpmDeviceUnavailableWindowDTO>> unavailableWindows(@RequestBody TpmDeviceAvailabilityQueryDTO query);

	/** 获取当前租户、工厂中指定设备的实际执行资格和未解除原单。 */
	@InternalCall
	@GetMapping("/tpmDeviceAvailability/execution")
	R<TpmDeviceExecutionStatusDTO> executionStatus(@RequestParam("deviceCode") String deviceCode);
}
