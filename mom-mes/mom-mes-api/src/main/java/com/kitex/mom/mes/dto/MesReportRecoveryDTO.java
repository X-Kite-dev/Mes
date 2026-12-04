package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/**
 * 工站与 PDA 的合格报工原号核对结果。只有正式成功或封存回执可以结束本机待核。
 *
 * @param requestId 原报工请求号
 * @param state FINAL 为正式回执，TIMING 为超时观察，UNCONFIRMED 为本次未查到结果
 * @param receipt 成功或封存的原正文回执，仅 FINAL 返回
 * @param timing 同一实名人员、租户、工厂的原超时观察，仅 TIMING 返回
 */
@Schema(description = "现场合格报工原号核对结果")
public record MesReportRecoveryDTO(
		@Schema(description = "原报工请求号") String requestId,
		@Schema(description = "FINAL、TIMING 或 UNCONFIRMED") String state,
		@Schema(description = "正式成功或封存回执") MesReportCommandReceiptDTO receipt,
		@Schema(description = "原超时观察的办理进度") Timing timing) {

	/**
	 * 按数据库时钟计算本次查询的办理进度。报工事务仍会核验实时许可及全部生产条件。
	 *
	 * @param caseId 原超时案件主键文本
	 * @param status 实际案件状态，或按时限算出的 EXPIRED、PROPOSAL_EXPIRED、NO_EXTENSION
	 * @param limitUntil 首次观察冻结的工艺延期上限，可空
	 * @param approvedUntil 已批准的报工截止时间，可空
	 * @param contextJson 首次超时报工保存的实名原号及输入正文，供现场与本地原提交核对
	 */
	@Schema(description = "原工艺时间例外的进度")
	public record Timing(
			@Schema(description = "原超时案件 ID") String caseId,
			@Schema(description = "本次查询的延期办理状态") String status,
			@Schema(description = "工艺延期上限") LocalDateTime limitUntil,
			@Schema(description = "已批准的报工截止时间") LocalDateTime approvedUntil,
			@Schema(description = "原超时报工上下文") String contextJson) {
	}
}
