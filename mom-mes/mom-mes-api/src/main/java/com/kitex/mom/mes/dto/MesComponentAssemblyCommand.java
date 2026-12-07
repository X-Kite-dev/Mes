package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/** 扫码装配命令，操作成功后按本人和原号回读。本格式中主键均以十进制文本传输。 */
@Schema(description = "总成扫码装配、拆下或换件命令")
public record MesComponentAssemblyCommand(
		@Schema(description = "客户端首次提交生成并保存的UUID原号") String requestId,
		@Schema(description = "准备时的实际租户主键") String expectedTenantId,
		@Schema(description = "准备时选定的工厂编码") String expectedFactoryCode,
		@Schema(description = "准备时的实名操作人主键") String expectedActorUserId,
		@Schema(description = "冻结装配规则的实际派工主键") String arrangeId,
		@Schema(description = "实际装配的总成规范序列号") String parentSerial,
		@Schema(description = "INSTALL装上、REMOVE拆下、REPLACE更换、HANDOVER开工前交接") String action,
		@Schema(description = "原派工冻结的装配槽位编码") String slotCode,
		@Schema(description = "新装部件的原投料主键，拆下时为空") String sourceFeedId,
		@Schema(description = "新装实物的仓储原序列号，拆下时为空") String componentSerial,
		@Schema(description = "办理前的安装凭证主键，首次安装时为空") String expectedInstallId,
		@Schema(description = "拆下或更换的实际原因，首次安装可空") String reason,
		@Schema(description = "SUBASSEMBLY为放行子总成，RECOVERED_COMPONENT为放行旧件，已投组件为空") String sourceKind,
		@Schema(description = "直接交接的同厂原库存主键") String sourceStockId,
		@Schema(description = "子总成原末序有效报工主键") String sourceReportId,
		@Schema(description = "返工旧件的独立质量放行回执主键") String sourceReleaseReceiptId,
		@Schema(description = "交接库存实际出生的入库流水主键") String sourceBirthFlowId,
		@Schema(description = "指定总成的工位人员确认收到所扫实物") Boolean handoverConfirmed
) {
	/** 派工上下文中的装配入口资格及可定位的原总成。只读探测不返回槽位、组件清单或回执正文。 */
	@Schema(description = "当前实际派工的组件装配入口")
	public record Entry(
			@Schema(description = "当前实名租户主键") String tenantId,
			@Schema(description = "当前实际工厂编码") String factoryCode,
			@Schema(description = "当前实名操作人主键") String actorUserId,
			@Schema(description = "当前实际派工主键") String arrangeId,
			@Schema(description = "具备原派工装配、交接或返工换件操作资格") boolean operate,
			@Schema(description = "当前派工已有正式装配或返工关联历史") boolean history,
			@Schema(description = "具有按本人原号读取装配回执的权限") boolean recover,
			@Schema(description = "当前派工一件可定位的历史总成规范码，无历史时为空") String historyParentSerial
	) {
	}
}
