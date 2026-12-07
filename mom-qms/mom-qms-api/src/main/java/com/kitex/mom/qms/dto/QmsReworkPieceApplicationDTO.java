package com.kitex.mom.qms.dto;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.OffsetDateTime;

/** 工序检验逐件返工申请的提交与岗位回执。 */
public final class QmsReworkPieceApplicationDTO {

	private QmsReworkPieceApplicationDTO() {
	}

	/**
	 * @param fingerprint 操作人已查看并留存的实物依据摘要
	 * @param reason 当前实物需要返工的实际原因
	 */
	public record Application(String fingerprint, String reason) {
	}

	/**
	 * @param id 返工申请号
	 * @param requestId 客户端首次提交生成的稳定请求号
	 * @param tenantId 申请租户
	 * @param factoryCode 实际工厂
	 * @param taskId 原质检任务
	 * @param pieceId 实际样本
	 * @param fingerprint 引用的逐件质量与生产依据摘要
	 * @param canonical 原生产规范单件码
	 * @param reportId 该件原报工号
	 * @param issueNo 提交时的来源计划
	 * @param stockId 提交时已核实的待判库存行
	 * @param warehouseCode 申请时线边仓库，可空
	 * @param siteCode 申请时库存工位，可空
	 * @param reason 处置岗填写的返工原因
	 * @param status REQUESTED 待交接，WITHDRAWN 已撤回
	 * @param actorId 原申请人
	 * @param createdAt 原申请时间
	 * @param withdrawnBy 撤回人，待交接时为空
	 * @param withdrawnAt 撤回时间，待交接时为空
	 */
	public record Receipt(String id, String requestId, String tenantId, String factoryCode, String taskId, String pieceId,
			String fingerprint, String canonical, String reportId, String issueNo, String stockId, String warehouseCode,
			String siteCode, String reason, String status, String actorId,
			@JsonFormat(shape = JsonFormat.Shape.STRING) OffsetDateTime createdAt, String withdrawnBy,
			@JsonFormat(shape = JsonFormat.Shape.STRING) OffsetDateTime withdrawnAt) {
	}

}
