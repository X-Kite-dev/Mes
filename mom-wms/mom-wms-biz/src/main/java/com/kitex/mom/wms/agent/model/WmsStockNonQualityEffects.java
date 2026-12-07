package com.kitex.mom.wms.agent.model;

import com.fasterxml.jackson.annotation.JsonFormat;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** 精确库存调查的普通调拨和盘点损益只读合同，数量按原库存单位传输。 */
public final class WmsStockNonQualityEffects {

	private static final String SNAPSHOT_TIME = "uuuu-MM-dd'T'HH:mm:ss.SSSSSSSSS";

	private WmsStockNonQualityEffects() {
	}

	/**
	 * @param factoryCode 调查冻结的工厂编码，须与当前已授权的真实工厂一致
	 * @param stockId 调查冻结的实时库存主键，允许回读已软归档的原行
	 * @param warehouseCode 调查冻结的实际仓库
	 * @param siteCode 调查冻结的原库位
	 * @param materialCode 调查冻结的物料编码
	 * @param batch 调查冻结的批次，原行无批次时为空
	 * @param unit 调查冻结的库存基本单位
	 * @param originalQty 调查时原行的实物数量，保留负库存原值
	 * @param observedAt 调查冻结的精确取证时间，保留小数秒
	 */
	@Schema(description = "非质量库存对账的冻结原调查")
	public record Query(@NotBlank @Size(max = 100) String factoryCode, @NotNull @Positive Long stockId,
	                    @NotBlank @Size(max = 100) String warehouseCode, @NotBlank String siteCode,
	                    @NotBlank String materialCode, String batch, @NotBlank String unit,
	                    @NotNull BigDecimal originalQty,
	                    @NotNull @JsonFormat(pattern = SNAPSHOT_TIME) LocalDateTime observedAt) {
	}

	/** 本次精确取证范围：已核所见事实、存在待核部分、读取前提缺失。 */
	public enum Availability {
		VERIFIED, PENDING, UNAVAILABLE
	}

	/** 对原库存行的出库扣减或入库增加。 */
	public enum Side {
		OUTBOUND, INBOUND
	}

	/** 已入账、仍在途、待实物返还、已经返还、差异待核或证据未闭合。 */
	public enum Result {
		POSTED, IN_TRANSIT, RETURN_PENDING, RETURNED, DISCREPANCY, PENDING
	}

	/**
	 * @param tenantId 从当前实名令牌确认的实际租户主键
	 * @param factoryCode 已授权的真实工厂编码
	 * @param warehouseCode 原库存实际仓库
	 * @param stockId 原库存主键，以长整数文本传输
	 * @param siteCode 原库存库位
	 * @param materialCode 原库存的物料编码
	 * @param batch 原库存的批次，无批次时为空
	 * @param unit 原库存基本单位
	 * @param originalQty 原调查的实物数量，以十进制文本传输
	 * @param observedAt 原调查取证时刻
	 * @param checkedAt 本次只读复核时刻
	 * @param currentQty 原行的当前活动实物数量，已确认归档时为零，原件缺失时为空
	 * @param archived 原行的实际归档状态，原件缺失或身份不符时为空
	 * @param transferStatus 同对象普通调拨证据的可读和待核状态
	 * @param countStatus 同对象正式盘点损益证据的可读和待核状态
	 * @param transfers 已获授权且与原库存主键关联的调拨出入账凭证
	 * @param counts 已获授权且与原库存主键关联的盘点损益凭证
	 * @param issues 当前取证范围的证据缺口，可用于原单人工复核
	 */
	@Schema(description = "原库存的普通调拨和正式盘点损益证据")
	public record Evidence(String tenantId, String factoryCode, String warehouseCode, String stockId,
	                       String siteCode, String materialCode, String batch, String unit, String originalQty,
	                       @JsonFormat(pattern = SNAPSHOT_TIME) LocalDateTime observedAt,
	                       @JsonFormat(pattern = SNAPSHOT_TIME) LocalDateTime checkedAt,
	                       String currentQty, Boolean archived, Availability transferStatus, Availability countStatus,
	                       List<Transfer> transfers, List<Count> counts, List<String> issues) {
	}

	/**
	 * @param billId 调拨原单主键，未核同仓归属时为空
	 * @param billNo 调拨原单号，未核同仓归属时为空
	 * @param side 该笔对原库存行的出库扣减或入库增加方向
	 * @param billSide 正式单据的查看侧，原仓收到在途退回时仍走发出侧
	 * @param warehouseCode 本次已授权的原仓
	 * @param lineId 原发出流水主键，入账无原流水证明时为空
	 * @param flowId 本笔实际出入库流水主键
	 * @param action 原单流水动作，历史未登记时为空
	 * @param allocationState 原单业务状态，未核同仓归属时为空
	 * @param status 本笔的实际入账和待核结果
	 * @param shippedQty 对原行实际扣减的数量，仅出库侧确认后提供
	 * @param receivedQty 同一份额已在目的仓核验实收的数量，证据不可用时为空
	 * @param returnedQty 同一份额退回原仓后已入账的数量，证据不可用时为空
	 * @param inTransitQty 有完整收退依据时按实际发出核余下在途数量，差异或不可核时为空
	 * @param signedQty 对原库存主键自身的有符号实际变化，出库为负、入库为正，待核时为空
	 * @param occurredAt 本笔实际出入库流水入账时间，历史缺失时为空
	 * @param originalEffectInWindow 原行出入账发生在调查后为true，早于调查为false，时点待核时为空
	 * @param targets 已获相应仓查看权限且核实出生凭证的各入账库存行
	 */
	@Schema(description = "普通调拨的原库存行及正式收退凭证")
	public record Transfer(String billId, String billNo, Side side, Side billSide, String warehouseCode,
	                       String lineId, String flowId, String action, String allocationState, Result status,
	                       String shippedQty, String receivedQty, String returnedQty, String inTransitQty,
	                       String signedQty, @JsonFormat(pattern = SNAPSHOT_TIME) LocalDateTime occurredAt,
	                       Boolean originalEffectInWindow, List<Target> targets) {
	}

	/**
	 * @param stockId 正式入账新生成的库存主键，以长整数文本传输
	 * @param warehouseCode 实际接收或退回原仓，仅在该侧已授权时提供
	 * @param siteCode 实际入账库位
	 * @param flowId 本笔收退实际入库流水主键
	 * @param action 实收 RECEIVE、退回 CANCEL_RETURN、批准溢收 OVER_ACCEPT 或溢收退回 OVER_RETURN
	 * @param quantity 已验证入账的实物数量，以十进制文本传输
	 * @param currentQty 同一库存主键当前活动实物量，已确认归档时为零，无有效数量时为空
	 * @param archived 入账库存行的当前归档状态
	 * @param occurredAt 实际入库时间
	 */
	@Schema(description = "已核实的调拨入账库存及该行现存量")
	public record Target(String stockId, String warehouseCode, String siteCode, String flowId, String action,
	                     String quantity, String currentQty, Boolean archived,
	                     @JsonFormat(pattern = SNAPSHOT_TIME) LocalDateTime occurredAt) {
	}

	/**
	 * @param planId 正式盘点计划主键，未核原计划归属时为空
	 * @param planNo 正式盘点计划单号，未核原计划归属时为空
	 * @param lineId 原盘点计划明细主键，未核原计划归属时为空
	 * @param billId 正式损益出入库单主键，未核单据范围时为空
	 * @param billNo 正式损益出入库单号，未核单据范围时为空
	 * @param billLineId 正式损益出入库明细主键，未核单据明细时为空
	 * @param flowId 对原行的实际收发库存流水主键
	 * @param warehouseCode 本次实际授权的盘点原仓
	 * @param side 盘亏扣减为 OUTBOUND，盘盈入账为 INBOUND
	 * @param status POSTED 为已核实调账，PENDING 为归属、审批或实物证据待核
	 * @param signedQty 本流水只作用于原库存主键的有符号实物数量，可核时以十进制文本传输，历史盘盈保留出生量
	 * @param occurredAt 实际损益收发流水入账时间，历史缺失时为空
	 * @param originalEffectInWindow 本笔过账在调查后为true，原行盘盈出生早于调查为false，时点待核时为空
	 */
	@Schema(description = "正式盘点损益在原库存行发生的有符号收发")
	public record Count(String planId, String planNo, String lineId, String billId, String billNo,
	                    String billLineId, String flowId, String warehouseCode, Side side, Result status,
	                    String signedQty, @JsonFormat(pattern = SNAPSHOT_TIME) LocalDateTime occurredAt,
	                    Boolean originalEffectInWindow) {
	}
}
