package com.kitex.mom.mes.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/** 批返工完工冻结产出的当前原库存核对，只用于现场查账。 */
public final class MesBatchReworkOutputStockDTO {

	private MesBatchReworkOutputStockDTO() {
	}

	/** 本次观察中原库存与完工冻结事实的核对状态。 */
	public enum State {
		/** 原库存仍按冻结产出量待复检，未观察到影响原库存的后续事实。 */
		PENDING_ORIGINAL,
		/** 已发现原库存或相关业务事实发生变化，具体类型见 flags。 */
		CHANGED,
		/** 当前快照未找到同组织的原库存行。 */
		MISSING,
		/** 当前原库存与冻结来源或状态不能核实。 */
		UNVERIFIED
	}

	/** 经原单核实的差异或后续业务事实。 */
	public enum Flag {
		/** 原库存数量变化。 */
		QUANTITY_CHANGED,
		/** 原库存质量状态变化。 */
		QUALITY_CHANGED,
		/** 原库存库位或容器变化。 */
		LOCATION_CHANGED,
		/** 当前报工、库存或原流水来源发生变化。 */
		LINEAGE_CHANGED,
		/** 存在影响该库存的现场交接。 */
		HANDOVER_ACTIVE,
		/** 存在影响该产出的交仓业务。 */
		WAREHOUSE_HANDOVER,
		/** 原产出库存存在后续流水或转换记录。 */
		STOCK_HISTORY_CHANGED,
		/** 核实原产出存在仓库入库申请占用。 */
		WAREHOUSE_RESERVED,
		/** 核实原产出存在仓库实收。 */
		WAREHOUSE_RECEIVED
	}

	/**
	 * 一张原完工所含产出库存的同一观察快照。
	 * @param tenantId 已授权的实际租户主键文本
	 * @param factoryCode 已授权的实际工厂编码
	 * @param taskId 原批返工工单主键文本
	 * @param requestId 原完工请求号
	 * @param outboxId 对应该次完工的发送原件主键文本
	 * @param membershipHash 全量冻结成员指纹，供分页与完工原件核对
	 * @param observedAt 读取当前库存的数据库观察时刻，UTC ISO 文本
	 * @param total 冻结成员全量笔数
	 * @param page 当前页码，从 1 起算
	 * @param size 当前页最多返回的成员笔数
	 * @param members 当前页对应的冻结成员及当前库存核对结果
	 */
	public record View(String tenantId, String factoryCode, String taskId, String requestId, String outboxId,
				String membershipHash, String observedAt, Integer total, Integer page, Integer size, List<Member> members) {
	}

	/**
	 * 一笔被冻结的结果库存和本次观察到的状态。
	 * @param reportId 冻结的产出原报工主键文本
	 * @param stockId 冻结的结果库存主键文本
	 * @param frozenQuantity 冻结的报工份额，按原单位以文本返回
	 * @param unit 原报工计量单位
	 * @param state 当前库存原件的核对状态
	 * @param currentQuantity 已核实原库存行的实际数量，按原单位以文本返回
	 * @param inspectionStatus 已核实原库存行的质量状态
	 * @param warehouseCode 已核实原库存行的线边仓编码，来源缺失时为空
	 * @param siteCode 已核实原库存行的账面库位编码，来源缺失时为空
	 * @param physicalLocationCode 独立交接确认的实际位置编码，未核实时为空
	 * @param physicalConfirmedAt 实际位置确认时刻，UTC ISO 文本，未核实时为空
	 * @param flags 已核实的差异或后续业务事实，可以为空列表
	 */
	public record Member(String reportId, String stockId, String frozenQuantity, String unit, State state,
				@JsonInclude(JsonInclude.Include.NON_NULL) String currentQuantity,
				@JsonInclude(JsonInclude.Include.NON_NULL) String inspectionStatus,
				@JsonInclude(JsonInclude.Include.NON_NULL) String warehouseCode,
				@JsonInclude(JsonInclude.Include.NON_NULL) String siteCode,
				@JsonInclude(JsonInclude.Include.NON_NULL) String physicalLocationCode,
				@JsonInclude(JsonInclude.Include.NON_NULL) String physicalConfirmedAt, List<Flag> flags) {
	}
}
