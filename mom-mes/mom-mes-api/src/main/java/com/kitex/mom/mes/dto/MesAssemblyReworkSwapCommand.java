package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/** 本人在实际返工工位核对新、旧组件。数据库主键使用十进制文本。 */
@Schema(description = "逐件返工的槽位换件准备")
public record MesAssemblyReworkSwapCommand(
		@Schema(description = "首次提交产生的UUID原号") String requestId,
		@Schema(description = "扫码准备时的实际租户主键") String expectedTenantId,
		@Schema(description = "扫码准备时选定的实际工厂") String expectedFactoryCode,
		@Schema(description = "扫码准备时的实名作业员主键") String expectedActorUserId,
		@Schema(description = "本轮逐件返工的实际派工") String arrangeId,
		@Schema(description = "QMS批准的总成规范序列号") String parentSerial,
		@Schema(description = "当前在位的原装配凭证主键") String previousInstallationId,
		@Schema(description = "实际扫描的原组件条码") String oldSerial,
		@Schema(description = "新件已经领到本派工的投料行主键") String newFeedId,
		@Schema(description = "新件原出库序列号，领用数量必须为一件") String newSerial,
		@Schema(description = "换下原件的工位隔离标签，报工成功后确认保管") String isolationLabel,
		@Schema(description = "实际换件原因，最多500字符") String reason
) {
	/** 原准备未报工时由实际派工人员取消，原号及审计结果永久保留。 */
	@Schema(description = "取消未应用的逐件返工换件准备")
	public record Cancel(
			@Schema(description = "待取消的准备原号") String requestId,
			@Schema(description = "当前实际租户主键") String expectedTenantId,
			@Schema(description = "当前实际工厂编码") String expectedFactoryCode,
			@Schema(description = "当前实名作业员主键") String expectedActorUserId,
			@Schema(description = "待取消准备的原返工派工主键") String arrangeId,
			@Schema(description = "取消原因，最多500字符") String reason
	) {
	}
}
