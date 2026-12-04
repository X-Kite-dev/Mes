package com.kitex.mom.qms.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** 工序放行退回待判的原处置、申请和独立复核，数量单位沿原质检任务。 */
public final class QmsDispositionReturnDTO {
	private QmsDispositionReturnDTO() {
	}

	/** @param receiptId 原处置主键文本
	 * @param requestKey 客户端生成的本次申请原号，网络重试沿用
	 * @param headId 预览时任务最新事件主键文本
	 * @param fingerprint 该事件原文指纹
	 * @param quantity 本次申请退回的数量
	 * @param reason 质检员确认的退回原因
	 */
	public record Apply(String receiptId, String requestKey, String headId, String fingerprint, BigDecimal quantity, String reason) {
	}

	/** @param approved 是否同意将本申请送交执行
	 * @param note 复核依据，成为原复核记录的一部分
	 */
	public record Review(Boolean approved, String note) {
	}

	/**
	 * @param id 原处置回执主键文本
	 * @param eventId 原正式质量事件主键文本
	 * @param requestId 原处置请求号
	 * @param kind 放行 RELEASE 或让步接收 CONCESSION
	 * @param quantity 原始放行数量
	 * @param remaining 扣除正式质量退回后仍属于该原回执的数量
	 * @param handledBy 原处置人员名称快照
	 * @param handledAt 原处置办理时间
	 */
	public record Source(String id, String eventId, String requestId, String kind, int quantity, int remaining, String handledBy,
			Instant handledAt) {
	}

	/**
	 * 原申请及办理记录。数量沿所选处置，时间为对应业务动作实际办结时间。
	 * @param id 申请主键文本
	 * @param receiptId 原处置回执主键文本
	 * @param requestKey 申请原号
	 * @param headId 申请时最新事件主键文本
	 * @param fingerprint 最新事件原文指纹
	 * @param quantity 申请退回的数量
	 * @param reason 申请原因
	 * @param requestedBy 申请人员主键文本
	 * @param requestedAt 申请时间
	 * @param status PENDING_REVIEW 待复核，APPROVED 已复核待办结，COMPLETED 已解保并办结，REJECTED 已驳回，WITHDRAWN 已撤回
	 * @param reviewedBy 独立复核人员主键文本，待复核时为空
	 * @param reviewNote 复核意见
	 * @param reviewedAt 复核时间
	 * @param withdrawnAt 申请人撤回时间
	 * @param dispositionEventId 所选原处置的正式事件号，供 MES 跨域核对实物
	 * @param qualityReceiptRemaining 此申请正式减量后原处置剩余数量，未入账为空
	 * @param qualityUsableAfter 正式减量时整张任务的可用数量
	 * @param qualityPendingAfter 正式减量时整张任务的待判数量
	 * @param preparationPhase 实物保全阶段，未指定凭证时为空
	 * @param mesReleasedBy MES 首次解除工单保全的执行人主键文本
	 * @param completedBy QMS 收妥回执并办结的人员主键文本，可与首次解保人不同
	 * @param completedAt QMS 办结时刻，未办结时为空
	 */
	public record Case(String id, String receiptId, String requestKey, String headId, String fingerprint,
			int quantity, String reason, String requestedBy, Instant requestedAt, String status, String reviewedBy,
			String reviewNote, Instant reviewedAt, Instant withdrawnAt, String dispositionEventId, String preparationPhase,
			Integer qualityReceiptRemaining, Integer qualityUsableAfter, Integer qualityPendingAfter,
			String mesReleasedBy, String completedBy, Instant completedAt) {
	}

	/**
	 * 复核时由正式事件核出的退回结果，数量单位沿原送检单。只有正式过账才能改变实际数量。
	 * @param tenantId 当前租户
	 * @param factoryCode 实际工厂
	 * @param actorId 读取依据的岗位人员
	 * @param caseId 原退回申请
	 * @param receiptId 选中的原处置回执
	 * @param headId 复核以此正式事件为前件
	 * @param fingerprint 前件原文指纹
	 * @param quantity 拟退回数量
	 * @param receiptRemaining 所选处置退回后的剩余份额
	 * @param usableBefore 质检任务当前已放行数
	 * @param usableAfter 退回后已放行数
	 * @param pendingBefore 当前待处置数
	 * @param pendingAfter 退回后待处置数
	 * @param retainedKinds 退回后仍有正数份额的处置类型，顺序与任务累计字段一致
	 */
	public record PostingBasis(String tenantId, String factoryCode, String actorId, String caseId, String receiptId,
			String headId, String fingerprint, int quantity, int receiptRemaining, int usableBefore, int usableAfter,
			int pendingBefore, int pendingAfter, List<String> retainedKinds) {
	}

	/** @param tenantId 当前真实租户主键文本
	 * @param factoryCode 当前获授权的工厂编码
	 * @param taskId 原工序质检任务主键文本
	 * @param actorId 本次登录的用户
	 * @param headId 当前正式检验事件，无事件时为空
	 * @param fingerprint 当前事件指纹
	 * @param sources 本页可追溯的原接受或让步处置
	 * @param moreSources 是否有下一页处置，按末行主键向前翻
	 * @param cases 本页申请及最新审核状态
	 * @param moreCases 是否有下一页申请
	 */
	public record Page(String tenantId, String factoryCode, String taskId, String actorId, String headId,
			String fingerprint, List<Source> sources, boolean moreSources, List<Case> cases, boolean moreCases) {
	}

	/**
	 * @param source 按原报检创建请求核实的工厂、人员、阶段及当前任务数量
	 * @param cases 本任务的退回申请，按主键倒序，与当前报工的实物数量分别核算
	 * @param hasMore 是否可用末行申请主键继续向前翻页
	 */
	public record ReportHistory(QmsProcedureDispositionBasisDTO.FromReport source, List<Case> cases, boolean hasMore) {
	}
}
