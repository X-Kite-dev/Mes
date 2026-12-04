package com.kitex.mom.tpm.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

/** 现场开机、接收、开工和报工所用的实物设备状态及当前业务封锁。 */
@Data
@Schema(description = "当前工厂的设备执行资格")
public class TpmDeviceExecutionStatusDTO {

	/** 设备主档所属租户。 */
	@Schema(description = "设备主档所属租户")
	private Long tenantId;

	/** 设备主档所属工厂编码。 */
	@Schema(description = "设备主档所属工厂编码")
	private String factoryCode;

	/** 当前工厂的实物设备编码。 */
	@Schema(description = "当前工厂的实物设备编码")
	private String deviceCode;

	/** 设备台账名称。 */
	@Schema(description = "设备台账名称")
	private String deviceName;

	/** 设备台账是否启用。 */
	@Schema(description = "设备台账是否启用")
	private Boolean enabled;

	/** 设备运行状态，对应 MDM 设备状态字典。 */
	@Schema(description = "设备运行状态，对应 MDM 设备状态字典")
	private String deviceState;

	/** 设备生产资格，1 为可用。 */
	@Schema(description = "设备生产资格，1 为可用")
	private String deviceUsable;

	/** 核验时仍阻断执行的点检、维修和保养原单；空列表表示本次查无阻断。 */
	@Schema(description = "核验时仍阻断执行的点检、维修和保养原单；空列表表示本次查无阻断")
	private List<TpmDeviceUnavailableWindowDTO> blockers;
}
