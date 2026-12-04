package com.kitex.mom.wms.dto;

import com.kitex.mom.wms.entity.organization.WmsOrganizationTransferBill;
import com.kitex.mom.wms.entity.organization.WmsOrganizationTransferPolicy;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 库存组织协同合同；公司/工厂/货权均由已确认策略和单据决定，不接受动作参数改写。
 */
public final class WmsOrganizationTransferDTO {
	private WmsOrganizationTransferDTO() {
	}

	public enum Action {
		CREATE, CONFIRM, SHIP, RECEIVE, CANCEL, REQUEST_RETURN, RETURN,
		PROPOSE_EXCEPTION, APPROVE_EXCEPTION, REJECT_EXCEPTION
	}

	@Data
	public static class PolicyCommand {
		private Long tenantId;
		private Long operatorId;
		private String factoryCode;
		private String warehouseCode;
		private String companyCode;
		private String companyName;
		private Boolean enabled;
		private Boolean crossCompany;
		private Integer expectedVersion;
	}

	@Data
	public static class Command {
		private Long tenantId;
		private Long operatorId;
		private String factoryCode;
		private String requestId;
		private Action action;
		private Long billId;
		private Integer expectedVersion;
		private String warehouseCode;
		private Long targetPolicyId;
		private String agreementRef;
		private String reason;
		private String evidence;
		private List<InputLine> lines;
	}

	@Data
	public static class InputLine {
		private Long lineId;
		private Long stockId;
		private BigDecimal quantity;
		private String siteCode;
		private String containerCode;
		private String barcode;
	}

	public record Context(int contractVersion, Long tenantId, String factoryCode, String operatorCode,
	                      String warehouseCode,
	                      List<Action> permissions, boolean canConfigure, Long operatorId) {
	}

	/**
	 * 双方核对的调拨行及数量；各数量均使用该行基本单位。
	 *
	 * @param sourceStockId 发出仓的原库存主键，仅发出仓可见，接收侧为空
	 */
	public record LineView(Long id, Long sourceStockId, String materialCode, String materialName, String batch,
	                       String unit, String barcode, boolean serialManaged, String qualityStatus,
	                       String qualityResult,
	                       BigDecimal quantity, BigDecimal received, BigDecimal returned, BigDecimal exception,
	                       BigDecimal remaining) {
	}

	public record Effect(Long lineId, String factoryCode, String warehouseCode, String action, Long stockId,
	                     Long flowId, BigDecimal quantity, LocalDateTime time) {
	}

	/**
	 * @param billId 正式组织调拨单主键
	 * @param billNo 正式组织调拨单号
	 * @param lineId 实际物料调拨明细主键
	 * @param kind 本侧的 SHIP 发出、RETURN 退回接收或 RECEIVE 调拨接收
	 * @param effectId 原调拨本侧的实物记账凭证主键
	 * @param flowId 本侧实际库存流水主键
	 * @param stockId 本侧实际扣减的库存或本次接收新建的库存行主键
	 * @param quantity 本侧实际变动量，按库存基本单位的十进制文本传输
	 * @param unit 本次实际记账的基本单位
	 * @param siteCode 本侧实物流水的已核库位编码
	 * @param occurredAt 本侧库存实际变动时间
	 */
	public record StockEffect(String billId, String billNo, String lineId, String kind, String effectId,
			String flowId, String stockId, String quantity, String unit, String siteCode, String occurredAt) {
	}

	/**
	 * @param truncated 本侧实物证据达到单次读取上限
	 * @param evidenceGap 部分本侧实物账缺少可匹配的正式凭证
	 * @param transfers 仅包含当前授权仓已证明的调拨实物记录
	 */
	public record OrganizationTransferView(Boolean truncated, Boolean evidenceGap, List<StockEffect> transfers) {
	}

	public record History(String requestId, Action action, String factoryCode, String operatorCode,
	                      String state, String reason, String evidence, LocalDateTime time) {
	}

	public record Detail(WmsOrganizationTransferBill bill, List<LineView> lines, List<Effect> effects,
	                     List<History> history, List<Action> actions, boolean effectsTruncated,
	                     boolean historyTruncated) {
	}

	public record StockPage(java.util.List<com.kitex.mom.wms.entity.WmsLiveStockEntity> records, Long nextCursor) {
	}

	public record Page(List<WmsOrganizationTransferBill> records, Long total) {
	}

	public record Receipt(int contractVersion, Long tenantId, String factoryCode, String operatorCode,
	                      String warehouseCode,
	                      String requestId, Action action, String status, Long billId, String billNo, String state,
	                      Integer version,
	                      String requestPayload, List<Effect> effects, LocalDateTime completedTime, String reason,
	                      Long operatorId) {
	}

	public record Operation(Long tenantId, String requestId, String factoryCode, String warehouseCode,
	                        String operatorCode, Action action, Long billId, String commandPayload,
	                        String resultPayload, String status,
	                        LocalDateTime completedTime, Long operatorId) {
	}
}
