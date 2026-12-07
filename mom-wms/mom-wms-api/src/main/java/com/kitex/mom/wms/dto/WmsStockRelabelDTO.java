package com.kitex.mom.wms.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/** 单件实物换码及原码复位的操作确认和永久凭证。 */
public final class WmsStockRelabelDTO {

	private WmsStockRelabelDTO() {
	}

	/**
	 * @param tenantId 当前登录租户主键，以长整数文本传输
	 * @param factoryCode 当前账号已取得读取权限的实际工厂
	 * @param warehouseCode 当前账号可查看库存明细的实际仓码
	 * @param canExecute 当前工厂与仓库均授权换码，且正式换码入口已就绪
	 * @param operatorId 当前实名操作者主键，以长整数文本传输
	 * @param operatorAccount 当前实名操作者账号，用于匹配本机保存的原号
	 * @param reversalReady 正式撤销换码的数据库记录与库存保护已就绪
	 * @param canReverse 当前账号具有工厂作业权及当前仓的撤销换码按钮权限
	 */
	@Schema(description = "核对单件换码的实际仓库与操作人")
	public record Context(String tenantId, String factoryCode, String warehouseCode, boolean canExecute,
			String operatorId, String operatorAccount, boolean reversalReady, boolean canReverse) {
	}

	/**
	 * @param warehouseCode 实际库存所在仓
	 * @param stockId 所选库存行主键，以长整数文本传输
	 * @param oldBarcode 实际扫描的在库旧码
	 * @param newBarcode 为这件实物换发的新码
	 * @param reason 实际换码原因
	 * @param requestId 同一原命令稳定使用的幂等号
	 */
	@Schema(description = "单件库存换码命令")
	public record Command(String warehouseCode, String stockId, String oldBarcode, String newBarcode, String reason,
			String requestId) {
	}

	/**
	 * @param stockId 预览选中的实际库存行主键
	 * @param tenantId 当前实名租户主键
	 * @param factoryCode 实际库存所属工厂
	 * @param warehouseCode 实际库存所属仓
	 * @param siteCode 当前实物所在库位，可空
	 * @param materialCode 当前库存物料编码
	 * @param oldBarcode 当前库存条码，历史缺失时为空
	 * @param quantity 当前库存实际数量，以基本单位十进制文本表示
	 * @param unit 当前库存量单位
	 * @param eligible 预览时原件符合换码条件，提交仍会重新核验
	 * @param reason 原件不符合换码条件时的当前原因
	 * @param canExecute 由服务端核对的本仓独立换码岗位权限
	 */
	@Schema(description = "单件库存换码预览")
	public record Preview(String stockId, String tenantId, String factoryCode, String warehouseCode, String siteCode,
			String materialCode, String oldBarcode, String quantity, String unit, Boolean eligible, String reason,
			Boolean canExecute) {
		/** 将当前账号的换码权限附在实际库存预览上。 */
		public Preview withCanExecute(boolean allowed) {
			return new Preview(stockId, tenantId, factoryCode, warehouseCode, siteCode, materialCode, oldBarcode, quantity,
					unit, eligible, reason, allowed);
		}
	}

	/**
	 * @param id 换码凭证主键
	 * @param requestId 稳定操作原号
	 * @param tenantId 实际操作租户主键
	 * @param factoryCode 实际操作工厂
	 * @param warehouseCode 实物换码所在仓
	 * @param siteCode 实物换码所在库位
	 * @param materialCode 同一实物的物料编码
	 * @param oldBarcode 换码前的原条码
	 * @param newBarcode 换码后生效的实际条码
	 * @param reason 按原请求固定的换码原因
	 * @param sourceStockId 换码前的原库存行主键
	 * @param targetStockId 同事务新建的后继库存行主键
	 * @param quantity 本次整件换码实际数量，以库存基本单位十进制文本表示
	 * @param unit 当前库存基本单位
	 * @param actorId 实际换码人员主键
	 * @param actorAccount 实际换码人员账号
	 * @param appliedAt 正式换码业务完成时间
	 */
	@Schema(description = "单件库存换码正式回执")
	public record Receipt(String id, String requestId, String tenantId, String factoryCode, String warehouseCode,
			String siteCode, String materialCode, String oldBarcode, String newBarcode, String reason, String sourceStockId,
			String targetStockId, String quantity, String unit, String actorId, String actorAccount, String appliedAt) {
	}

	/**
	 * @param warehouseCode 本次撤销所在的实际仓库
	 * @param originalRelabelId 所选原换码凭证主键，以长整数文本传输
	 * @param expectedStockId 已核对的当前实物库存主键，以长整数文本传输
	 * @param currentBarcode 操作人实扫的当前条码
	 * @param restoreBarcode 操作人实扫的拟恢复原条码
	 * @param reason 本次撤销换码的原因
	 * @param requestId 同一撤销正文稳定使用的永久幂等号
	 */
	@Schema(description = "按同件实物与原换码凭证恢复原条码")
	public record ReversalCommand(String warehouseCode, String originalRelabelId, String expectedStockId,
			String currentBarcode, String restoreBarcode, String reason, String requestId) {
	}

	/**
	 * @param eligible 当前实物及其后续流转已核实，允许恢复原条码
	 * @param reason 当前不可撤销原因，允许撤销时可空
	 * @param originalRelabelId 正式原换码凭证主键，以长整数文本传输
	 * @param currentStockId 对应的实际库存行，以长整数文本传输，证据缺失时可空
	 * @param currentBarcode 同一件实物的当前条码，证据缺失时可空
	 * @param restoreBarcode 本次须恢复的原换码前条码，证据缺失时可空
	 * @param warehouseCode 本次复位实际仓库
	 * @param siteCode 当前实物所在库位，证据缺失时可空
	 * @param containerCode 当前实物所在容器，散件可空
	 * @param materialCode 当前实物物料，证据缺失时可空
	 * @param quantity 可撤销实物数量，使用库存基本单位的十进制文本表示，证据缺失时可空
	 * @param unit 该库存基本单位，证据缺失时可空
	 * @param canReverse 当前账号经服务端核准的撤销换码岗位权限
	 */
	@Schema(description = "单件撤销换码预览")
	public record ReversalPreview(Boolean eligible, String reason, String originalRelabelId, String currentStockId,
			String currentBarcode, String restoreBarcode, String warehouseCode, String siteCode, String containerCode,
			String materialCode, String quantity, String unit, Boolean canReverse) {

		/** 附加当前仓的正式撤销换码权限。 */
		public ReversalPreview withCanReverse(boolean allowed) {
			return new ReversalPreview(eligible, reason, originalRelabelId, currentStockId, currentBarcode,
					restoreBarcode, warehouseCode, siteCode, containerCode, materialCode, quantity, unit, allowed);
		}
	}

	/**
	 * @param id 本次正式撤销凭证主键，以长整数文本传输
	 * @param originalRelabelId 本次被撤销的原换码凭证主键
	 * @param currentStockId 本次撤销扣回的当前实物库存主键
	 * @param targetStockId 同一件实物恢复原条码后新生的库存行主键
	 * @param requestId 本次正式撤销的永久幂等号
	 * @param reason 按原提交正文保存的撤销原因
	 * @param currentBarcode 本次撤销前的实扫当前条码
	 * @param restoreBarcode 本次恢复后生效的实扫原条码
	 * @param warehouseCode 本次撤销实际仓库
	 * @param siteCode 本次撤销时的实际库位
	 * @param containerCode 本次撤销时的实际容器，散件可空
	 * @param materialCode 同一件实物的真实物料编码
	 * @param quantity 本次还原同一整件的数量，以基本单位十进制文本表示
	 * @param unit 库存基本单位
	 * @param actorId 实际办理人的稳定主键，以长整数文本传输
	 * @param actorAccount 当时办理人保存的账号，恢复原号按上方主键核验
	 * @param appliedAt 正式撤销换码完成的数据库时间
	 */
	@Schema(description = "单件撤销换码永久回执")
	public record ReversalReceipt(String id, String originalRelabelId, String currentStockId, String targetStockId,
			String requestId, String reason, String currentBarcode, String restoreBarcode, String warehouseCode,
			String siteCode, String containerCode, String materialCode, String quantity, String unit, String actorId,
			String actorAccount, String appliedAt) {
	}
}
