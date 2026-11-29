package com.kitex.mom.tpm.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/** 点巡检生产封锁的独立解除命令及其可引用的维修原单。 */
public final class TpmCheckTaskDTO {

	private TpmCheckTaskDTO() {
	}

	@Data
	@Schema(description = "按原点检任务解除生产封锁")
	public static class ReleaseCommand {

		/** 当前组织下点检任务的主键。 */
		@Schema(description = "点检任务主键")
		private Long taskId;

		/** 本次解除的稳定请求号，重试沿用原号和原文。 */
		@Schema(description = "解除请求号")
		private String requestId;

		/** 解除人确认封锁可解除的业务原因。 */
		@Schema(description = "解除原因")
		private String releaseReason;

		/** 可回查的现场复检或维修验收依据。 */
		@Schema(description = "解除证据")
		private String releaseEvidence;

		/** 实际设备已完成的维修任务号，转维修封锁时必填。 */
		@Schema(description = "关联的已完成维修任务号")
		private String relatedRepairTaskCode;
	}

	/**
	 * @param taskId 点检任务主键文本
	 * @param tenantId 原任务所属租户主键文本
	 * @param factoryCode 原任务所属工厂
	 * @param deviceCode 被封锁的设备
	 * @param blockStatus 点检封锁当前状态，BLOCKED 为封锁中，RELEASED 为已解除
	 * @param requestId 成功解除时保存的请求号，尚未解除时为空
	 * @param repairTaskCode 成功解除时引用的维修原单号，无关联时为空
	 */
	@Schema(description = "点检原任务的解除回执")
	public record ReleaseState(String taskId, String tenantId, String factoryCode, String deviceCode,
			String blockStatus, String requestId, String repairTaskCode) {}

	/**
	 * @param taskCode 可在解除时引用的已完成维修任务号
	 * @param repairTime 原维修单记录的维修时间，历史未登记时为空
	 */
	@Schema(description = "点检设备的已完成维修单")
	public record RepairOption(String taskCode, LocalDateTime repairTime) {}

	/**
	 * @param taskId 发起查询的点检任务主键文本
	 * @param tenantId 原任务的租户主键文本
	 * @param factoryCode 原任务所属工厂
	 * @param deviceCode 被封锁的设备编码
	 * @param page 页码，从一开始
	 * @param total 符合当前筛选条件的维修单数
	 * @param items 本页可选维修单，每页二十条
	 */
	@Schema(description = "按原点检任务分页选择维修证据")
	public record ReleaseRepairs(String taskId, String tenantId, String factoryCode, String deviceCode,
			int page, long total, List<RepairOption> items) {}
}
