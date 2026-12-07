package com.kitex.mom.wms.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/** 按原库内移库履历办理实物复位的外部合同。 */
public final class WmsSiteMoveReversalDTO {

	private WmsSiteMoveReversalDTO() {
	}

	/**
	 * @param tenantId 当前认证租户主键，以长整数文本传输
	 * @param factoryCode 当前账号已获授权的实际工厂
	 * @param warehouseCode 当前账号可查看移动凭证的实际仓库
	 * @param canExecute 该仓反向移库已启用，且当前账号具有该仓和工厂的作业权限
	 * @param operatorId 当前实名操作人主键，以长整数文本传输
	 * @param operatorAccount 当前实名操作账号，用于恢复本机保存的原号
	 */
	@Schema(description = "反向移库作业身份和授权仓库")
	public record Context(String tenantId, String factoryCode, String warehouseCode, boolean canExecute,
			String operatorId, String operatorAccount) {
	}

	/**
	 * @param warehouseCode 原库内移库的实际仓库
	 * @param originalMoveId 已生效的原移库记录主键，以长整数文本传输
	 * @param expectedCurrentStockId 页面已核对的当前实际库存主键，以长整数文本传输
	 * @param requestId 原确认命令的永久幂等号
	 * @param reason 现场办理反向移库的原因
	 */
	@Schema(description = "按确切原移库及当前存量办理反向移库")
	public record Command(String warehouseCode, String originalMoveId, String expectedCurrentStockId, String requestId,
			String reason) {
	}

	/**
	 * @param eligible 原件和当前状态允许办理反向移库
	 * @param reason 原件不可办理时的业务原因，可空
	 * @param originalMoveId 原库内移库记录主键
	 * @param originalBillNo 原移库单号，历史尚未登记时可空
	 * @param currentStockId 可由原单确认的当前实际库存主键，证据不足时可空
	 * @param warehouseCode 本次选中的实际仓库
	 * @param sourceSiteCode 反向移库前的当前库位，历史缺失时可空
	 * @param targetSiteCode 反向移库应返回的原库位，历史缺失时可空
	 * @param materialCode 原件物料编码，历史缺失时可空
	 * @param materialName 原件物料名称，可空
	 * @param quantity 拟复位业务数量，以原库存单位的十进制文本传输
	 * @param unit 拟复位数量对应的库存单位，证据不足时可空
	 * @param barcode 原件条码，按物料管理要求可空
	 * @param batchCode 原件批次，按物料管理要求可空
	 * @param containerCode 反向移库前的当前容器，散件为空
	 * @param targetContainerCode 反向移库应返回的原容器，散件为空
	 * @param canExecute 当前账号经服务端确认的本仓反向移库岗位权限
	 */
	@Schema(description = "按原移库记录核对当前库存和返回库位")
	public record Preview(Boolean eligible, String reason, String originalMoveId, String originalBillNo,
			String currentStockId, String warehouseCode, String sourceSiteCode, String targetSiteCode, String materialCode,
			String materialName, String quantity, String unit, String barcode, String batchCode, String containerCode,
			String targetContainerCode, Boolean canExecute) {

		/** 附加仓级岗位权限与因仓库作业配置禁止复位的原因。 */
		public Preview withAccess(boolean allowed, String configurationReason) {
			boolean available = eligible && configurationReason == null;
			String blockedReason = configurationReason == null ? reason : configurationReason;
			return new Preview(available, blockedReason, originalMoveId, originalBillNo, currentStockId, warehouseCode,
					sourceSiteCode, targetSiteCode, materialCode, materialName, quantity, unit, barcode, batchCode,
					containerCode, targetContainerCode, allowed);
		}
	}

	/**
	 * @param originalMoveId 已办理反向移库的原移动记录主键
	 * @param originalBillNo 原移动单号，历史无单号时可空
	 * @param currentStockId 反向移库实际扣减的库存主键
	 * @param warehouseCode 反向移库发生的实际仓库
	 * @param sourceSiteCode 反向移动实际出库的库位
	 * @param targetSiteCode 反向移动实际返回的原库位
	 * @param materialCode 已复位实物的物料编码
	 * @param materialName 已复位实物的保存物料名称，可空
	 * @param quantity 已复位的实际数量，以原库存单位十进制文本传输
	 * @param unit 已复位数量的库存单位
	 * @param barcode 已复位实物的保存条码，按物料管理要求可空
	 * @param batchCode 已复位实物的保存批次，按物料管理要求可空
	 * @param containerCode 反向移库前实际容器，散件为空
	 * @param targetContainerCode 反向移库后的实际容器，散件为空
	 * @param reversalMoveId 新反向移库记录的永久主键
	 * @param reversalBillNo 新反向移库正式单号
	 * @param reversalStockId 反向移库入账的新库存主键
	 * @param requestId 原确认命令的永久幂等号
	 * @param reason 保存的原反向移库原因
	 * @param actor 实际办理反向移库时保存的账号，账号变更后仍保留原凭证
	 * @param actorId 实际办理人的稳定主键，原号恢复时核对此身份，以长整数文本传输
	 * @param appliedAt 数据库登记反向移库成功的时间
	 */
	@Schema(description = "反向移库永久回执")
	public record Receipt(String originalMoveId, String originalBillNo, String currentStockId, String warehouseCode,
			String sourceSiteCode, String targetSiteCode, String materialCode, String materialName, String quantity,
			String unit, String barcode, String batchCode, String containerCode, String targetContainerCode,
			String reversalMoveId, String reversalBillNo, String reversalStockId, String requestId, String reason,
			String actor, String actorId, String appliedAt) {
	}
}
