package com.kitex.mom.mes.dto;

import java.util.Set;

/** 放行退回的实物保全合同。数量沿原工序检验单，所有业务主键在 JSON 中使用十进制文本。 */
public final class MesDispositionPreparation {
	private MesDispositionPreparation() {
	}

	/** 两个域分别保存同一份选择原文。准备与取消都绑定同一张已复核申请。
	 * @param tenantId 真实租户
	 * @param factoryCode 实际工厂
	 * @param inspectionId 原工序质检任务
	 * @param caseId 异岗复核通过的退回申请
	 * @param receiptId 被选的原放行处置
	 * @param eventId 对应原放行事件
	 * @param headId 复核时任务最新事件
	 * @param fingerprint 最新事件原文指纹
	 * @param proofId 所选实际库存转换凭证
	 * @param quantity 申请退回的正整数数量
	 * @param openedBy 首次选择这笔实物的人员
	 */
	public record Selection(String tenantId, String factoryCode, String inspectionId, String caseId,
			String receiptId, String eventId, String headId, String fingerprint, String proofId, int quantity,
			String openedBy) {
	}

	/** @param phase QMS 准备、保全、解除中、解除，或已签发 POSTING、实物回执已确认 MES_POSTED；MES 准备回执只返回 HELD 或 CANCELED
	 * @param selection 两端原件均可独立核对的目标实物
	 */
	public record Receipt(String phase, Selection selection) {
	}

	/**
	 * MES 已完成实物和报工数量转换的永久回执。所有数量均以原报工单位表示。
	 * @param selection 原复核选择，重试核对整份选择
	 * @param reportId 实际扣减的报工号
	 * @param stockId 原放行库存号
	 * @param pendingStockId 整行退回沿原库存号，拆分时为新待判库存号
	 * @param unit 沿原报工、原凭证和库存核实的计量单位
	 * @param stockBefore 原库存入账前的数量
	 * @param releasedAfter 本笔报工入账后的可用量
	 * @param pendingAfter 本笔报工入账后的待判量
	 * @param postedBy 首次实际执行人员，后续同号恢复时保留
	 */
	public record Posting(Selection selection, String reportId, String stockId, String pendingStockId,
			String unit, String stockBefore, String releasedAfter, String pendingAfter, String postedBy) {
	}

	/**
	 * 在当前读取人的组织内核对原申请的实物入账。
	 * @param selection 该申请实际保全的处置、数量和实物凭证
	 * @param actorId 本次查询人员，与首次入账人员分别保留
	 * @param posting 已入账回执，尚未产生时为空
	 */
	public record PostingView(Selection selection, String actorId, Posting posting) {
	}

	/**
	 * 已应用并解除生产保全的永久回执。
	 * @param selection 原质检任务、批准申请及指定实物
	 * @param eventFingerprint QMS 正式退回事件的原文摘要
	 * @param applicationFingerprint MES 已提交的应用快照摘要
	 * @param releasedBy 首次解除生产保全的 MES 执行人，即使换人恢复也保留原值
	 */
	public record Completion(Selection selection, String eventFingerprint, String applicationFingerprint, String releasedBy) {
	}

	/** 只接受本申请已在 MES 正式应用的减量事件。 */
	public static final String COMPLETE = "DISPOSITION_RETURN_COMPLETE_V1";

	/** 只用于已保全原申请的正式现场入账，准备和取消入口不接受该签名动作。 */
	public static final String POST = "DISPOSITION_RETURN_POST_V1";
	public static final String RESERVE = "DISPOSITION_RETURN_RESERVE_V1";
	public static final String CANCEL = "DISPOSITION_RETURN_CANCEL_V1";

	/** 与整批修订共用已配置的签名运输，两种业务的操作名互斥，均按原申请号恢复。 */
	public static boolean supported(String operation) {
		return operation != null && Set.of(RESERVE, CANCEL).contains(operation);
	}
}
