package com.kitex.mom.qms.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.OffsetDateTime;

/** 质量处置岗在车间已接收的那一件实物上签发返工指令。 */
public final class QmsReworkPieceVerdict {

	private QmsReworkPieceVerdict() {
	}

	/**
	 * @param canonical 本次复扫的规范单件码
	 * @param reason 撤签原因，签发时沿用原申请中的返工原因
	 */
	@Schema(description = "复扫原件并签发或撤签")
	public record Command(String canonical, String reason) {
	}

	/**
	 * @param applicationId 逐件返工原申请主键
	 * @param requestId 申请永久请求号
	 * @param tenantId 原申请所在租户
	 * @param factoryCode 实际工厂
	 * @param taskId 原工序检验任务
	 * @param pieceId 本任务中的不合格样本
	 * @param canonical 已交接的规范单件码
	 * @param reportId 本件原报工主键
	 * @param stockId 本件原待判库存主键
	 * @param issueNo 原件唯一来源计划
	 * @param reason 签发时采纳的返工原因
	 * @param signedBy 首次签发人
	 * @param signedAt 指令签发时刻
	 * @param revokedBy 撤签人，指令有效时为空
	 * @param revokedAt 撤签时刻
	 * @param revokeReason 质检员记录的撤签原因
	 */
	@Schema(description = "单件返工指令及撤签凭证")
	public record Receipt(String applicationId, String requestId, String tenantId, String factoryCode,
			String taskId, String pieceId, String canonical, String reportId, String stockId, String issueNo,
			String reason, String signedBy, @JsonFormat(shape = JsonFormat.Shape.STRING) OffsetDateTime signedAt,
			String revokedBy, @JsonFormat(shape = JsonFormat.Shape.STRING) OffsetDateTime revokedAt, String revokeReason) {
	}
}
