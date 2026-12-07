package com.kitex.mom.mes.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.OffsetDateTime;

/** MES 对已签发的单件返工指令进行实物判退。数量恒为原报工基本单位一件。 */
public final class MesReworkPiecePosting {

	private MesReworkPiecePosting() {
	}

	/** @param canonical 车间再次扫描的原实物规范码 */
	public record Scan(String canonical) {
	}

	/**
	 * @param applicationId 质检逐件申请主键
	 * @param requestId 此申请的永久请求号
	 * @param tenantId 已授权租户
	 * @param factoryCode 实际工厂
	 * @param canonical 已过账实物的规范码
	 * @param reportId 原报工主键
	 * @param stockId 原线边库存主键
	 * @param issueNo 本件判退的来源计划号
	 * @param allocationId 冻结 APS 来源行，直接计划单可空
	 * @param proofId 待判转为判退的质量库存凭证主键
	 * @param postedBy 首次过账人的主键
	 * @param postedAt MES 入账时刻
	 * @param planStatus 同笔计划通知的投递状态，RECEIVED 表示已获 PLAN 确认
	 */
	@Schema(description = "逐件判退的 MES 原单及计划回写状态")
	public record Receipt(String applicationId, String requestId, String tenantId, String factoryCode,
			String canonical, String reportId, String stockId, String issueNo, String allocationId, String proofId,
			String postedBy, @JsonFormat(shape = JsonFormat.Shape.STRING) OffsetDateTime postedAt, String planStatus) {
	}
}
