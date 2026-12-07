package com.kitex.mom.wms.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 委外末序交仓使用的原号命令。办理人员和业务组织始终由服务端确定。 */
public final class WmsOutsourceTerminalHandoverDTO {

	public static final String REQUEST_PATTERN = "[A-Za-z0-9_-]{16,100}";
	public static final String ID_PATTERN = "[1-9][0-9]{0,18}";

	private WmsOutsourceTerminalHandoverDTO() {
	}

	/** 办理侧仍须校验本动作的仓级或车间权限。 */
	public enum Action {
		/** 车间将一笔有效委外实绩交指定成品仓。 */
		SUBMIT,
		/** 原申请人取消尚未实收的交仓。 */
		CANCEL,
		/** 仓管扫描原实物并登记实际入库。 */
		RECEIVE,
		/** 有权仓管对原实收申请红冲。 */
		APPLY_REVERSE,
		/** 独立复核人批准，将原仓库存退还车间。 */
		APPROVE_REVERSE,
		/** 独立复核人驳回本轮红冲申请。 */
		REJECT_REVERSE,
		/** 原申请人撤回尚未复核的红冲。 */
		RETRACT_REVERSE
	}

	/**
	 * @param requestId 本次动作永久原号，重放须沿同一原正文
	 * @param action 本次办理动作，车间交接与仓储过账各用本侧入口
	 * @param operationCode 原委外末序工序任务号，车间命令必填
	 * @param resultId 首次提交选择的已确认实绩 ID，以文本传输
	 * @param handoverId 后续动作引用的交仓主单 ID，以文本传输
	 * @param warehouseCode 实际目标仓编码，须与原申请一致
	 * @param siteCode 本次 WMS 实收使用的实际库位，其他动作留空
	 * @param containerCode 本次 WMS 实收使用的实际容器，按目标仓配置填写
	 * @param scanCode 接收时扫描的原实物标识或原出库单号，其他动作留空
	 * @param reason 取消、红冲申请及复核的实际理由，选单或实收时留空
	 */
	@Schema(description = "委外末序实际交仓命令")
	public record Command(
			@NotBlank @Pattern(regexp = REQUEST_PATTERN) String requestId,
			@NotNull Action action,
			@Size(max = 100) String operationCode,
			@Pattern(regexp = ID_PATTERN) String resultId,
			@Pattern(regexp = ID_PATTERN) String handoverId,
			@NotBlank @Size(max = 100) String warehouseCode,
			@Size(max = 100) String siteCode,
			@Size(max = 100) String containerCode,
			@Size(max = 200) String scanCode,
			@Size(max = 300) String reason) {
	}
}
