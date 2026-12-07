package com.kitex.mom.qms.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/** 实际工厂的工序逐件返工审批配置，以及原不合格品单可选择的实物。 */
public final class QmsPieceReworkApproval {

	private QmsPieceReworkApproval() {
	}

	/**
	 * @param processCode 已发布给当前工厂使用的主工序编码
	 * @param qualityDirect 允许质检处置岗位直接签发。关闭时须先发布 MRB 决策
	 * @param expectedRevision 页面读到的当前版本号，首次设置填 0
	 */
	@Schema(description = "保存工序逐件返工审批配置")
	public record Change(String processCode, Boolean qualityDirect, Long expectedRevision) {
	}

	/**
	 * @param processCode 当前工厂的主工序编码
	 * @param qualityDirect 当前配置是否允许质检直接签发
	 * @param revision 已生效的版本号文本
	 * @param changedBy 配置人账号
	 * @param changedAt 配置生效时间，带时区
	 */
	public record Policy(String processCode, boolean qualityDirect, String revision, String changedBy, String changedAt) {
	}

	/**
	 * @param pieceId 原工序检验样本主键文本
	 * @param canonical 已核对实物的规范单件码
	 * @param reportId 该件实际生产报工主键文本
	 * @param issueNo 该件唯一来源计划
	 * @param reason 原质量岗申请返工的原因
	 */
	public record Candidate(String pieceId, String canonical, String reportId, String issueNo, String reason) {
	}

	/**
	 * @param mode 当前可用的签发路径，QUALITY_DIRECT、MRB、WAIT_MRB、UNAVAILABLE 或 LEGACY
	 * @param ncrNo 当前原不合格品单号，未关联时为空
	 */
	public record Entry(String mode, String ncrNo) {
	}
}
