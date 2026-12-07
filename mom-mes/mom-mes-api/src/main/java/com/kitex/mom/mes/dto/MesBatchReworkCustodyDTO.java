package com.kitex.mom.mes.dto;

import java.util.List;

/** 批量返工原实物在车间接件及退回时的点交命令和原凭证。 */
public final class MesBatchReworkCustodyDTO {

	private MesBatchReworkCustodyDTO() {
	}

	/**
	 * @param actionId 本次接件或退回首次提交时生成并在重试时保留的 UUID
	 * @param checks 按实际原库存归并的现场核对结果，全部已批准份额必须点齐
	 */
	public record Command(String actionId, List<Check> checks) {
	}

	/**
	 * @param stockId 本工厂原线边库存主键文本
	 * @param quantity 现场实际点收或退回的正整数，按原工序检验单位填写
	 * @param evidence 扫描的原实物码或实际批次交接凭证
	 */
	public record Check(String stockId, String quantity, String evidence) {
	}

	/** 已批准待接件、原件已变化、车间保管中、实物已退回。 */
	public enum State {
		READY, STALE, HELD, RETURNED
	}

	/** 有可识别实物标签时核对原码，其余按实际批次凭证点数。 */
	public enum VerificationMode {
		LABEL, VOUCHER
	}

	/**
	 * @param stockId 本工厂原线边库存主键文本
	 * @param reportId 该原库存的实际原报工主键文本
	 * @param quantity 本次按原库存合计的批准件数文本，使用所列单位
	 * @param unit 原工序检验冻结的计量单位
	 * @param stockCode 原实物标识，没有业务标签时为空
	 * @param materialBatch 原库存登记的物料批次编号，供点交时核对凭证
	 * @param warehouseCode 原线边库存仓编号，原件未登记时为空
	 * @param siteCode 原线边库存工位编号，原件未登记时为空
	 * @param verificationMode 本行现场需要原实物扫码或批次凭证点交
	 * @param verificationCode LABEL 模式核对的原实物码
	 * @param receivedEvidence 首次接件留存的现场点交凭证，未接件时为空
	 * @param returnedEvidence 首次退回留存的现场退回凭证，未退回时为空
	 */
	public record Stock(String stockId, String reportId, String quantity, String unit, String stockCode, String materialBatch,
			String warehouseCode, String siteCode, VerificationMode verificationMode, String verificationCode,
			String receivedEvidence, String returnedEvidence) {
	}

	/**
	 * @param taskId 本厂原工序检验任务主键文本
	 * @param basisId 原质检批准的批量返工依据 UUID
	 * @param state 原件可办理、待核、车间保管中或已退回
	 * @param reason 原件待核时的业务提示，其他状态为空
	 * @param stocks 本次逐库存合计的实物份额，待核时为空列表
	 * @param receivedBy 首次接件实际人员主键文本，未接件时为空
	 * @param receivedAt 首次接件业务时刻，未接件时为空
	 * @param receiveActionId 首次接件动作 UUID，未接件时为空
	 * @param returnedBy 首次退回实际人员主键文本，未退回时为空
	 * @param returnedAt 首次退回业务时刻，未退回时为空
	 * @param returnActionId 首次退回动作 UUID，未退回时为空
	 */
	public record View(String taskId, String basisId, State state, String reason, List<Stock> stocks, String receivedBy,
			String receivedAt, String receiveActionId, String returnedBy, String returnedAt, String returnActionId) {
	}

	/** @param actionId 首次实际判退过账时生成并在重试中保留的 UUID */
	public record PostingCommand(String actionId) {
	}

	/** @param stockId 逐笔判退所用的原库存行
	 * @param resultStockId 本次实际形成或改判的结果库存行
	 * @param reportId 库存对应的原工序报工
	 * @param proofId 对应的判退库存明细凭证
	 * @param quantity 已实际判退的原计量单位数量文本
	 * @param unit 原工序检验计量单位 */
	public record PostingLine(String stockId, String resultStockId, String reportId, String proofId,
			String quantity, String unit) {
	}

	/** @param taskId 当前实际工厂的原工序检验任务
	 * @param basisId 原批量返工依据 UUID
	 * @param authorizationId 首次生效的原签发指令 UUID
	 * @param postingActionId 首次判退库存过账动作 UUID
	 * @param postedBy 实际库存过账人主键文本
	 * @param postedAt 实际判退过账时刻
	 * @param lines 逐原库存保存的已过账份额及凭证 */
	public record Posting(String taskId, String basisId, String authorizationId, String postingActionId,
			String postedBy, String postedAt, List<PostingLine> lines) {
	}
}
