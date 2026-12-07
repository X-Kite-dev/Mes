package com.kitex.mom.qms.dto;

import java.util.List;

/** 实际工厂批量返工直批配置和原实物签发、撤签及过账回执。 */
public final class QmsBatchReworkInstructionDTO {

	private QmsBatchReworkInstructionDTO() {
	}

	/** @param processCode 当前实际工厂的主工序编号
	 * @param expectedRevision 页面当前配置版本，首次设置为零
	 * @param qualityDirect 是否明确启用批量质检直批 */
	public record Change(String processCode, String expectedRevision, Boolean qualityDirect) {
	}

	/** @param processCode 当前实际工厂的主工序编号
	 * @param revision 配置的不可变版本
	 * @param qualityDirect 配置是否启用批量质检直批
	 * @param changedBy 实际配置人员主键文本
	 * @param changedAt 配置保存时刻 */
	public record Policy(String processCode, String revision, Boolean qualityDirect, String changedBy, String changedAt) {
	}

	/** @param actionId 首次签发或撤签时生成并保留的动作 UUID
	 * @param reason 本次实际签发或撤签依据 */
	public record Action(String actionId, String reason) {
	}

	/** 待签发、需会签、待实物交接、原案冲突、已签发、已撤签或已经库存判退过账。 */
	public enum State {
		READY, WAIT_MRB, WAIT_CUSTODY, CASE_CONFLICT, SIGNED, REVOKED, POSTED
	}

	/** @param stockId 过账所核对的原库存行
	 * @param resultStockId 本次实际判退形成或改判的库存行
	 * @param reportId 对应的原工序报工
	 * @param proofId 该库存行的判退流水凭证
	 * @param quantity 判退份额的实际数量文本
	 * @param unit 原报工计量单位 */
	public record Line(String stockId, String resultStockId, String reportId, String proofId, String quantity, String unit) {
	}

	/** @param taskId 当前实际工厂的原工序检验任务
	 * @param basisId 已复核的原实物依据 UUID
	 * @param state 原号现在的办理状态
	 * @param reason 未就绪时的实际业务说明
	 * @param caseId 已核对的原不合格品单主键
	 * @param policyRevision 首次签发所采用或当前待签发的批量策略版本
	 * @param authorizationId 首次签发动作 UUID
	 * @param authorizedBy 实际签发人主键文本
	 * @param authorizedAt 首次签发时刻
	 * @param authorizationReason 签发时的质检依据
	 * @param revokeActionId 首次撤签动作 UUID
	 * @param revokedBy 实际撤签人主键文本
	 * @param revokedAt 首次撤签时刻
	 * @param revokeReason 原撤签原因
	 * @param postingActionId 首次库存过账动作 UUID
	 * @param postedBy 实际过账人员主键文本
	 * @param postedAt 首次库存过账时刻
	 * @param lines 实际判退库存证明，尚未过账时为空 */
	public record View(String taskId, String basisId, State state, String reason, String caseId, String policyRevision,
			String authorizationId, String authorizedBy, String authorizedAt, String authorizationReason,
			String revokeActionId, String revokedBy, String revokedAt, String revokeReason,
			String postingActionId, String postedBy, String postedAt, List<Line> lines) {
	}
}
