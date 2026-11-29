package com.kitex.mom.tpm.service;

import com.kitex.mom.tpm.dto.TpmDeviceAvailabilityQueryDTO;
import com.kitex.mom.tpm.dto.TpmDeviceExecutionStatusDTO;
import com.kitex.mom.tpm.dto.TpmDeviceUnavailableWindowDTO;

import java.util.List;

public interface TpmDeviceAvailabilityService {

    List<TpmDeviceUnavailableWindowDTO> unavailableWindows(TpmDeviceAvailabilityQueryDTO query);

	/** 按当前组织读取实物设备和执行时的封锁。没有唯一设备或无法核实组织时拒绝查询。 */
	TpmDeviceExecutionStatusDTO executionStatus(String deviceCode);
}
