package com.kitex.mom.plan.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** APS 原发布计划在 PLAN 的实际成品数量回写。雪花主键及产品数量均按十进制文本传输。 */
@Schema(description = "APS 原发布来源的 PLAN 成品回写")
public record PlnApsInboundFeedbackDTO(
		@Schema(description = "原下达单主键") String outboxId,
		@Schema(description = "A3 原发布请求号") String publishRequestId,
		@Schema(description = "原计划主键") String issueId,
		@Schema(description = "原计划编号") String issueNo,
		@Schema(description = "原发布产品编码") String productCode,
		@Schema(description = "当前实际租户主键") String tenantId,
		@Schema(description = "当前已核权工厂") String factoryCode,
		@Schema(description = "此来源关联工单的回写结果") List<Order> orders) {

	/**
	 * 同一原工单在同一数据库快照的来源账和 PLAN 回写。
	 * @param taskId 原 MES 工单主键
	 * @param taskCode 原 MES 工单编码
	 * @param batchNo 原 APS 执行批号，非批次单可空
	 * @param allocated 此工单冻结给所选计划的额度，单位同原产品
	 * @param mesNet 同一读取快照的 MES 来源账净量，单位同原产品
	 * @param confirmedNet PLAN 已受理的正负增量净额，存在无法核对的原件时为空
	 * @param waiting 涉及此来源并等待 PLAN 受理的原动作笔数
	 * @param unresolved 来源、回执或守恒待核的笔数
	 * @param eventCount 涉及此来源的原动作总数
	 * @param events 优先展示待核及待受理的原动作，其余按记录时间倒序
	 */
	@Schema(description = "一张原工单的计划回写核对")
	public record Order(String taskId, String taskCode, String batchNo, String allocated, String mesNet,
			String confirmedNet, int waiting, int unresolved, int eventCount, List<Event> events) {
	}

	/**
	 * 所选计划的一笔原动作及其实际 PLAN 回执。
	 * @param kind 原动作类型，包括申请、红冲、未收货作废及委外正反向
	 * @param reference 原动作稳定编号
	 * @param requestId 所选计划的永久回写号，无法核定时为空
	 * @param state CONFIRMED 已受理、WAITING 待受理或 UNVERIFIED 待核
	 * @param quantity PLAN 本次实际受理的有符号产品数量，待受理及待核时为空
	 * @param receivedAt PLAN 记录这笔原回写的当地业务时间，未受理时为空
	 */
	@Schema(description = "原动作的计划回执")
	public record Event(String kind, String reference, String requestId, String state, String quantity, String receivedAt) {
	}
}
