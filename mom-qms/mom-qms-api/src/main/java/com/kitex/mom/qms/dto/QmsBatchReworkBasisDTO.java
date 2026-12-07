package com.kitex.mom.qms.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;

import java.io.IOException;
import java.util.List;

/** 批量返工原批次实物依据的提名、复核及原号回读合同。 */
public final class QmsBatchReworkBasisDTO {

	private QmsBatchReworkBasisDTO() {
	}

	/**
	 * @param requestId 首次提交前产生及保留的 UUID 原号
	 * @param shares 按实际批次凭证选择的原判退实物份额
	 * @param voucherNote 本次点交所核对的原批次凭证说明
	 */
	public record Submit(
			@JsonDeserialize(using = Text.class) String requestId,
			List<Share> shares,
			@JsonDeserialize(using = Text.class) String voucherNote) {
	}

	/**
	 * @param reportId 来源工序原报工主键文本
	 * @param stockId 对应的原线边库存主键文本
	 * @param issueId 原计划实发主键文本，原手工无计划时为空
	 * @param quantity 按原检验计量单位填写的正整数十进制文本
	 * @param evidenceToken 候选原件的当前证据摘要
	 */
	public record Share(
			@JsonDeserialize(using = Text.class) String reportId,
			@JsonDeserialize(using = Text.class) String stockId,
			@JsonDeserialize(using = Text.class) String issueId,
			@JsonDeserialize(using = Text.class) String quantity,
			@JsonDeserialize(using = Text.class) String evidenceToken) {
	}

	/**
	 * @param action 独立质检复核动作
	 * @param reason 必填的复核或取消说明
	 */
	public record Review(
			@JsonDeserialize(using = Text.class) String action,
			@JsonDeserialize(using = Text.class) String reason) {
	}

	/** 质检独立确认、驳回原件提名，或取消本次已批准的原件。 */
	public enum ReviewAction {
		APPROVE, REJECT, CANCEL
	}

	/** 原件已提交、批准、驳回，或已取消预占并保留原审批。 */
	public enum Status {
		SUBMITTED, APPROVED, REJECTED, CANCELLED
	}

	/**
	 * @param issueId 原计划实发主键文本，有计划时须由实际来源确定
	 * @param issueNo 原计划实发业务单号
	 * @param quantity 本原计划实发份额，使用原件单位的十进制文本
	 */
	public record PlanSource(String issueId, String issueNo, String quantity) {
	}

	/**
	 * @param reportId 原工序报工主键文本
	 * @param stockId 原工序判退份额对应的线边库存主键文本
	 * @param stockCode 实际原库存可识别的实物标识
	 * @param workOrderCode 原生产工单编号
	 * @param operationCode 原生产工序编号
	 * @param mode 原报工冻结的批量报工模式
	 * @param unit 原检验计量单位
	 * @param availableQty 当前可提出核对的实物数量，使用原检验单位
	 * @param failedQty 在正式判断事件上明确的原判退数量，使用原检验单位
	 * @param resultEventId 原检验判定事件主键文本
	 * @param stockState 当前实际原库存业务状态
	 * @param evidenceToken 提交时须核对的候选原件摘要
	 * @param planSources 精确已查明的计划实际来源，手工无计划的一项为空编号
	 * @param siteCode 实际原库存在账的站点编号，缺实物点位时可空
	 * @param warehouseCode 实际原库存的线边仓编号，缺明确仓时可空
	 */
	@JsonIgnoreProperties(ignoreUnknown = true)
	public record Candidate(String reportId, String stockId, String stockCode, String workOrderCode,
			String operationCode, String mode, String unit, String availableQty, String failedQty,
			String resultEventId, String stockState, String evidenceToken, List<PlanSource> planSources,
			String siteCode, String warehouseCode) {
	}

	/**
	 * @param reportId 原工序报工主键文本
	 * @param stockId 实际原库存主键文本
	 * @param issueId 原计划实发主键文本，无计划时为空
	 * @param quantity 本笔已提交的原件数量，使用所列质检单位
	 * @param evidenceToken 本笔份额的提交证据摘要
	 * @param issueNo 原计划实发业务单号，无计划时为空
	 * @param unit 原生产报工冻结的质检计量单位
	 * @param stockCode 原库存可识别的实物标识
	 * @param workOrderCode 原生产工单编号
	 * @param operationCode 原生产工序编号
	 */
	@JsonIgnoreProperties(ignoreUnknown = true)
	public record ReceiptShare(String reportId, String stockId, String issueId, String quantity,
			String evidenceToken, String issueNo, String unit, String stockCode, String workOrderCode, String operationCode) {
	}

	/**
	 * @param requestId 首次提交前保留的 UUID 原号
	 * @param taskId 当前实际工厂下的原工序检验任务主键文本
	 * @param voucherNote 原批次实物凭证说明
	 * @param status 原号实物依据的当前状态
	 * @param submittedBy 实际提交人员主键文本
	 * @param submittedAt 首次提交时刻
	 * @param reviewedBy 实际审批或驳回人员主键文本，未复核时为空
	 * @param reviewedAt 审批或驳回时刻，未复核时为空
	 * @param reviewReason 原审批或驳回说明，未复核时为空
	 * @param cancelledBy 取消已批准原件的实际人员主键文本，未取消时为空
	 * @param cancelledAt 取消时刻，未取消时为空
	 * @param cancelReason 实际取消说明，未取消时为空
	 * @param shares 原号首次登记的实物份额及数量单位
	 */
	public record Receipt(String requestId, String taskId, String voucherNote, Status status, String submittedBy,
			String submittedAt, String reviewedBy, String reviewedAt, String reviewReason, String cancelledBy,
			String cancelledAt, String cancelReason, List<ReceiptShare> shares) {
	}

	/**
	 * @param records 原任务中当前页的批量返工实物依据
	 * @param page 从一开始的页码
	 * @param size 每页最多展示的原号数量
	 * @param total 原任务全部原号数
	 */
	public record ReceiptPage(List<Receipt> records, Integer page, Integer size, Integer total) {
	}

	/** 防止浏览器数值反序列化时已丢失的原件主键被隐式转回文本。 */
	private static final class Text extends StdDeserializer<String> {
		private Text() {
			super(String.class);
		}

		@Override
		public String deserialize(JsonParser parser, DeserializationContext context) throws IOException {
			if (!parser.hasToken(JsonToken.VALUE_STRING)) {
				return context.reportInputMismatch(String.class, "批量返工原件标识、数量与凭证须使用文本");
			}
			return parser.getText();
		}
	}
}
