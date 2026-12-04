package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

/** 从已授权的成品收货通知回读本次 MES 入库申请的来源计划分摊。数量均按原成品基本单位。 */
public final class MesNoticePlanShares {

	private MesNoticePlanShares() {
	}

	/**
	 * WMS 从实际通知取得的原件。MES 按本地组织、工单、申请、指纹和数量再次核验。
	 *
	 * @param tenantId 原通知租户
	 * @param factoryCode 实际工厂
	 * @param noticeId 仓库通知主键
	 * @param taskId 来源 MES 工单主键
	 * @param warehouseCode 原收货仓
	 * @param requestId MES 原入库申请号
	 * @param fingerprint 原 MES 申请的事实指纹
	 * @param quantity 原通知正向数量
	 */
	public record Origin(Long tenantId, String factoryCode, Long noticeId, Long taskId, String warehouseCode,
			String requestId, String fingerprint, BigDecimal quantity) {
	}

	/**
	 * 当前申请在各来源计划上的 MES 账面份额。
	 *
	 * @param issueId 原来源计划主键文本
	 * @param issueNo 本申请冻结的来源计划号
	 * @param allocated 本笔实际记入该计划的数量
	 * @param released MES 已按原通知释放的数量，包含作废及实物红冲
	 * @param remaining 该计划在本申请内的净量
	 * @param sequence 来源在原 APS 批次中的冻结顺序
	 * @param planned 本批冻结给该来源的数量，与本次申请量使用同一基本单位
	 */
	@Schema(description = "本次入库申请的逐计划数量")
	public record Row(String issueId, String issueNo, String allocated, String released, String remaining,
			Integer sequence, String planned) {
	}

	/** ACTIVE 为有效申请，VOID_PENDING 和 VOIDED 分别表示作废待 PLAN 确认和已确认。 */
	public enum State {
		ACTIVE, VOID_PENDING, VOIDED, NO_BATCH, UNVERIFIED
	}

	/**
	 * @param tenantId 实际租户主键文本
	 * @param factoryCode 实际工厂
	 * @param noticeId 原通知主键文本
	 * @param taskId 原工单主键文本
	 * @param requestId MES 原申请号
	 * @param batchNo APS 执行批次，普通工单为空
	 * @param state 本笔申请的分摊状态；NO_BATCH 为普通工单，UNVERIFIED 为历史来源待核
	 * @param rows 完整核对后按冻结顺序列出各来源，含本次未获份额的计划
	 * @param allocationModeLabel 原工单冻结的入库分摊方式名称，普通工单及分摊待核时为空
	 * @param reversalBasis 本通知已在 MES 受理且可逐笔核平的成品红冲摘要，缺少可核收件时为空
	 */
	@Schema(description = "成品通知的来源计划分摊")
	public record View(String tenantId, String factoryCode, String noticeId, String taskId, String requestId,
			String batchNo, State state, List<Row> rows, String allocationModeLabel, String reversalBasis) {

		/** 沿用已有只读调用构造合同。该构造方式没有逐笔红冲依据。 */
		public View(String tenantId, String factoryCode, String noticeId, String taskId, String requestId,
				String batchNo, State state, List<Row> rows, String allocationModeLabel) {
			this(tenantId, factoryCode, noticeId, taskId, requestId, batchNo, state, rows, allocationModeLabel, null);
		}

		/** 核远端实际返回的组织与原件，避免将其他通知的分摊展示给当前岗位。 */
		public boolean matches(Origin origin) {
			return Objects.equals(tenantId, origin.tenantId().toString()) && Objects.equals(factoryCode, origin.factoryCode())
					&& Objects.equals(noticeId, origin.noticeId().toString()) && Objects.equals(taskId, origin.taskId().toString())
					&& Objects.equals(requestId, origin.requestId()) && state != null && rows != null;
		}
	}
}
