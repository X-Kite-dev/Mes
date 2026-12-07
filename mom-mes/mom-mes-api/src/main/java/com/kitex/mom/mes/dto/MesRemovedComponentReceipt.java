package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 返工旧件按原标签接收的扫码合同。物料、数量及报工从换件原账核定。
 */
public final class MesRemovedComponentReceipt {

	private MesRemovedComponentReceipt() {
	}

	/** 在当前实际工厂核对已过账换件的两份实物标识。 */
	public record Scan(
			@Schema(description = "实际拆下的旧件所在的原隔离标签") String isolationLabel,
			@Schema(description = "换件时登记的原组件序列号") String oldSerial) {
	}

	/** 现场确认接收同一预览旧件，保留接受方及原始扫码。 */
	public record Confirm(
			@Schema(description = "预览时已核对的租户主键文本") String expectedTenantId,
			@Schema(description = "预览时已核对的实际工厂编码") String expectedFactoryCode,
			@Schema(description = "预览时已核对的质检用户主键文本") String expectedActorUserId,
			@Schema(description = "已预览的实际换件主键文本") String swapId,
			@Schema(description = "与预览相同的实物双码") Scan scan) {
	}

}
