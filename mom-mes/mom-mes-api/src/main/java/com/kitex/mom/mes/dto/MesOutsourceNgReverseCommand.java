package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 按原生隔离申请或办理纠正。主键以十进制文本传输，避免终端损失精度。
 *
 * @param captureId 当前租户、工厂的原不良隔离采集主键
 * @param requestId 当前动作的稳定请求号，提交结果未知时原号重试
 * @param action 申请、批准、驳回或撤回
 * @param applicationId 原申请主键，首次申请时为空
 * @param reason 实际申请、审批或撤回理由
 */
public record MesOutsourceNgReverseCommand(
		@Schema(description = "原生不良实物隔离主键")
		@NotBlank
		@Pattern(regexp = "[1-9][0-9]{0,18}") String captureId,
		@Schema(description = "本次动作的稳定请求号")
		@NotBlank
		@Pattern(regexp = "[A-Za-z0-9_-]{8,100}") String requestId,
		@Schema(description = "申请、批准、驳回或撤回")
		@NotNull Action action,
		@Schema(description = "原申请主键，首次申请为空")
		@Pattern(regexp = "[1-9][0-9]{0,18}") String applicationId,
		@Schema(description = "原件纠正办理理由")
		@NotBlank
		@Size(max = 500) String reason) {

	/** 原不良隔离的审批动作。 */
	public enum Action {
		APPLY,
		APPROVE,
		REJECT,
		WITHDRAW
	}
}
