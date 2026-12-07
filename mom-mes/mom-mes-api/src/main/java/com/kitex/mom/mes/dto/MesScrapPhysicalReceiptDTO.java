package com.kitex.mom.mes.dto;

import java.util.List;

/** 手工制程报废对已有现场处置原件的归档合同。 */
public final class MesScrapPhysicalReceiptDTO {

	private MesScrapPhysicalReceiptDTO() {
	}

	/** 从已核实的现场执行结果关联一笔原回执。 */
	public record Command(
			/** 原实物处置执行主键，以文本保留完整精度。 */ String executionId,
			/** 操作员查看的原审核轮次。 */ Integer expectedVersion) {
	}

	/** 已校验的实物报废原件和关联信息。 */
	public record Receipt(
			/** 原 MES 隔离案件主键。 */ String caseId,
			/** 实物扣减执行主键。 */ String executionId,
			/** 异岗验证主键。 */ String verificationId,
			/** 真实原生产报工主键。 */ String reportId,
			/** 真实原生产工单。 */ String orderCode,
			/** 真实原工序任务。 */ String operationCode,
			/** 实物扣减的原单位。 */ String unit,
			/** 实物扣减的原量文本。 */ String quantity,
			/** 实物实际扣减时刻。 */ String appliedAt,
			/** 本次关联归档时刻，关联前为空。 */ String linkedAt,
			/** 关联归档人的账号，关联前为空。 */ String linkedBy) {
	}

	/** 本轮审核实际关联量以及原件链。 */
	public record View(
			/** 认证租户。 */ String tenantId,
			/** 实际工厂。 */ String factoryCode,
			/** 手工制程报废原单主键。 */ String scrapId,
			/** 当前审核轮次。 */ int auditVersion,
			/** 当前轮审核确认的原量，未形成原件时为空。 */ String approvalQuantity,
			/** 已关联的实物原量，原单位由 unit 给出。 */ String coveredQuantity,
			/** 冻结审核单位。 */ String unit,
			/** AUDIT_REQUIRED、NONE、PARTIAL 或 COMPLETE。 */ String state,
			/** 已永久关联的实物回执。 */ List<Receipt> items) {
	}
}
