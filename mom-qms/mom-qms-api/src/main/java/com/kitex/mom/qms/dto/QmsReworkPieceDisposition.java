package com.kitex.mom.qms.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/** 从已判退实物核对正式处置、返工协调单、MES 工单及后续复检。 */
public final class QmsReworkPieceDisposition {

	private QmsReworkPieceDisposition() {
	}

	/** @param canonical 岗位复扫的原实物规范码 */
	public record Scan(String canonical) {
	}

	/**
	 * @param applicationId 原逐件申请主键文本
	 * @param requestId 原申请永久号
	 * @param tenantId 操作租户主键文本
	 * @param factoryCode 实际工厂
	 * @param taskId 原工序检验任务
	 * @param pieceId 该检验任务中的实物样本
	 * @param canonical 规范单件码
	 * @param reportId 原有效单件报工
	 * @param issueNo 此单件所属的来源计划
	 * @param proofId MES 一件实际判退的库存凭证
	 * @param reason 原质检申请的返工原因
	 * @param handleId QMS 正式处置明细，尚未确认时为空
	 * @param handled 原检验任务当前累计已处置件数
	 * @param usable 原检验任务当前累计可用件数
	 * @param remaining 原检验任务尚待处置件数
	 * @param orderStatus 原返工协调单状态，尚未生成时为空
	 * @param reworkCode MES 已接收的返工工单号
	 * @param reinspectionId 返工完工后已登记的复检任务
	 */
	@Schema(description = "已过账实物的正式返工处置及单据进度")
	public record Detail(String applicationId, String requestId, String tenantId, String factoryCode,
			String taskId, String pieceId, String canonical, String reportId, String issueNo, String proofId,
			String reason, String handleId, Integer handled, Integer usable, Integer remaining,
			String orderStatus, String reworkCode, String reinspectionId) {
	}
}
