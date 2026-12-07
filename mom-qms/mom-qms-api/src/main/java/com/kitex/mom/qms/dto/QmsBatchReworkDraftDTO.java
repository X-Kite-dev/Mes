package com.kitex.mom.qms.dto;

import java.util.List;

/** 批量返工已判退原件的标准 MES 草稿申请和同号回执。 */
public final class QmsBatchReworkDraftDTO {

	private QmsBatchReworkDraftDTO() {
	}

	/** @param actionId 首次申请草稿生成并保留的 UUID */
	public record Command(String actionId) {
	}

	/** 已可申请、已保存原号待 MES 回执、已查到 MES 草稿。 */
	public enum State {
		READY, PENDING, DRAFT
	}

	/** 批量返工原份额采用 APS 冻结分配、工单直接计划或明确无计划。 */
	public enum PlanMode {
		APS, LEGACY, NO_PLAN
	}

	/** @param allocationId APS 冻结来源份额主键文本，直接计划无此主键
	 * @param issueId 实际来源计划的主键文本
	 * @param issueNo 实际来源计划的业务号
	 * @param quantity 原单位下已批准的来源计划份额文本 */
	public record PlanShare(String allocationId, String issueId, String issueNo, String quantity) {
	}

	/** @param tenantId 原件所属租户主键文本
	 * @param factoryCode 原件所属实际工厂
	 * @param taskId 原工序检验任务主键文本
	 * @param basisId 原批量实物依据 UUID
	 * @param requestId 同一原件约定的 MES 去重请求号
	 * @param state 原工单草稿申请当前阶段
	 * @param authorizationId 原质量签发 UUID
	 * @param postingActionId 原 MES 判退过账 UUID
	 * @param quantity 本次已判退且获准建单的原单位数量文本
	 * @param unit 原工单冻结的计量单位
	 * @param sourceTaskCode 原实际生产工单号
	 * @param sourceProduceTaskCode 原实际工序任务号
	 * @param processCode 原冻结主工序编号
	 * @param matCode 原生产物料编号
	 * @param reason 原质量签发依据
	 * @param planMode 原计划归属口径
	 * @param planShares 已批准的来源计划份额，无计划时为空列表
	 * @param actionId 首次申请草稿动作 UUID，未提交时为空
	 * @param requestedBy 首次申请人员主键文本，未提交时为空
	 * @param requestedAt 首次申请时刻，未提交时为空
	 * @param mesTaskId MES 实际生成的返工工单主键文本，未取得回执时为空
	 * @param mesTaskCode MES 实际生成的返工工单号，未取得回执时为空
	 * @param boundAt MES 工单与原申请登记关联的时刻，未取得回执时为空 */
	public record View(String tenantId, String factoryCode, String taskId, String basisId, String requestId, State state,
			String authorizationId, String postingActionId, String quantity, String unit, String sourceTaskCode,
			String sourceProduceTaskCode, String processCode, String matCode, String reason, PlanMode planMode,
			List<PlanShare> planShares, String actionId, String requestedBy, String requestedAt,
			String mesTaskId, String mesTaskCode, String boundAt) {
	}
}
