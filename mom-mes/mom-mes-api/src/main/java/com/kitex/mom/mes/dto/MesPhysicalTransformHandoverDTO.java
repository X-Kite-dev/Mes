package com.kitex.mom.mes.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.kitex.mom.mes.dto.MesPhysicalTransformTraceDTO.ReleasedInput;

import java.util.List;

/** 转换产出原单交仓协议，主键、单号及实物数量均保持完整文本。 */
public final class MesPhysicalTransformHandoverDTO {

	private MesPhysicalTransformHandoverDTO() {
	}

	/**
	 * 为一条真实转换产出库存预约交仓，办理整份库存或已确认的可交余量。
	 *
	 * @param requestId 当前操作生成并保留的唯一原请求号
	 * @param stockId 同组织合格产出或异岗质量放行的实际在制库存 ID
	 * @param warehouseCode 当前工厂实际收货仓编码
	 * @param expectedRemainderFingerprint 余量交仓须提交本次余额与来源的观察摘要，未发生供撤的原交仓可空
	 */
	public record Prepare(String requestId, String stockId, String warehouseCode, String expectedRemainderFingerprint) {
	}

	/** @param reason 原预约人在仓库尚未实收时释放预约的原因 */
	public record Release(String reason) {
	}

	/**
	 * 指向原转换产出、原库存和对应仓库通知的永久交仓凭证。
	 *
	 * @param requestId 原交仓请求号
	 * @param holdId 永久预约主键
	 * @param stockId 原转换产出库存主键
	 * @param outputId 原转换产出主键，质量放行沿用初始 NG 输出编号
	 * @param executionId 原转换执行主键
	 * @param warehouseCode 实际收货仓编码
	 * @param materialCode 本次交仓实物物料
	 * @param unit 原产出计量单位
	 * @param identifier 实际交仓份额的原实物标识
	 * @param batch 实际交仓份额的原批次，可空
	 * @param quantity 以原产出单位记录的本轮预约数量
	 * @param status MES 侧业务状态，HELD、RELEASED、POSTED 或 REVERSED
	 * @param warehouseStatus WMS 侧待受理、已受理、未受理、已取消或已实收状态
	 * @param warehouseNoticeId 对应的实际 WMS 通知主键，未受理时可空
	 * @param preparedById 原提交人主键，仅用于辨认本人可释放原件
	 * @param acceptedById 实际仓库受理人主键，可空
	 * @param canceledById 实际仓库作废人主键，可空
	 * @param releasedById 实际 MES 释放人主键，可空
	 * @param preparedAt 冻结本轮预约时间
	 * @param releasedAt 未收或分收全部红回后实际解除占用的时间，可空
	 * @param acceptedAt 仓库实际受理时间，可空
	 * @param canceledAt 原仓作废未收通知或关闭全部红回分收通知的时间，可空
	 * @param releaseReason MES 原号解除的原因，可空
	 * @param cancelReason WMS 原号作废的原因，可空
	 * @param receiptId 实收永久回执主键，实收入账后返回
	 * @param inBillId 实际 WMS 入库单主键，实收入账后返回
	 * @param inBillNo 实际 WMS 入库单号，可空
	 * @param containerCode 实际收货容器编码，可空
	 * @param wmsStockId 实际 WMS 入账库存主键，实收入账后返回
	 * @param wmsInFlowId 实际 WMS 入账流水主键，实收入账后返回
	 * @param mesOutFlowId 实际 MES 交仓出库流水主键，实收入账后返回
	 * @param siteCode 实际收货库位编码，实收入账后返回
	 * @param receivedAt 实际实收入账时间
	 * @param receivedById 实际收货操作人主键
	 * @param reversalState 原实收关联的最近冲销申请状态，可空
	 * @param reversalRequestId 实收冲销原请求号，有对应申请时返回
	 * @param reversalApplicantId 实收冲销申请人主键，有对应申请时返回
	 * @param reversalReason 实收冲销申请原因，有对应申请时返回
	 * @param reversalReviewReason 实收冲销申请的复核或撤回意见，可空
	 * @param reversalId 实收冲销永久凭证主键，仅已冲销返回
	 * @param reversalBillNo 实际 WMS 冲销单号，仅已冲销返回
	 * @param wmsOutFlowId WMS 实际冲销出库流水主键，仅已冲销返回
	 * @param mesReturnFlowId MES 原件恢复入库流水主键，仅已冲销返回
	 * @param reversedAt 实收冲销实际过账时间，仅已冲销返回
	 * @param reversedById 实收冲销实际办理人主键，仅已冲销返回
	 * @param handoverRound 同一实际产出的交仓轮次，升级前返回为空
	 * @param previousHandoverRequestId 上轮已冲销的交仓原号，首轮为空
	 * @param previousReceiptId 上轮实收永久凭证主键，首轮为空
	 * @param previousReversalId 上轮正式冲销永久凭证主键，首轮为空
	 * @param previousReversalBillNo 上轮 WMS 实际冲销单号，首轮为空
	 * @param originType 已质量放行的转换不良为 TRANSFORM_NG_RELEASE；直接合格产出沿旧回执可空
	 * @param qualityCaseId 同原 NG 输出的实际质量案件，仅质量放行来源有值
	 * @param qualityReleaseReceiptId 形成此独立库存份额的异岗放行回执，仅质量放行来源有值
	 * @param outputSpecKey 在联产原工艺中冻结的产出规格，旧同物料转换省略
	 * @param equivalentUnit 联产来源分配的共同当量单位
	 * @param equivalentQuantity 本次交仓实物对应的共同当量，以十进制文本保存
	 * @param releasedQuantity 余量交仓的原始放行量，按本行实物单位
	 * @param supplyConsumedQuantity 此放行库存已净供出的量，按本行实物单位
	 * @param releasedEquivalentQuantity 原放行量对应共同当量，非联产省略
	 * @param remainderFingerprint 余量及供撤凭证原摘要，旧回执省略
	 * @param releasedInput 再次转换直接投入及其原质量放行的上游分配，其他交仓省略
	 * @param shares 冻结给本次交仓实物的原投入及分配当量份额
	 * @param splitClosureStatus 原分收通知的关闭状态，WMS_CLOSED 待原申请人解除，RELEASED 已解除，普通原单为空
	 * @param previousSplitHandover 本次预约之前同一库存最近完成的分收关单及解占凭证，适用时返回
	 */
	@JsonIgnoreProperties(ignoreUnknown = true)
	public record Receipt(String requestId, String holdId, String stockId, String outputId, String executionId,
			String warehouseCode, String materialCode, String unit, String identifier, String batch, String quantity,
			String status, String warehouseStatus, String warehouseNoticeId, String preparedById, String acceptedById,
			String canceledById, String releasedById, String preparedAt, String releasedAt, String acceptedAt,
			String canceledAt, String releaseReason, String cancelReason, String receiptId, String inBillId,
			String inBillNo, String containerCode, String wmsStockId, String wmsInFlowId, String mesOutFlowId,
			String siteCode, String receivedAt, String receivedById, String reversalState, String reversalRequestId,
			String reversalApplicantId, String reversalReason, String reversalReviewReason, String reversalId,
			String reversalBillNo, String wmsOutFlowId, String mesReturnFlowId, String reversedAt, String reversedById,
			Integer handoverRound, String previousHandoverRequestId, String previousReceiptId, String previousReversalId,
			String previousReversalBillNo, String originType, String qualityCaseId, String qualityReleaseReceiptId,
			@JsonInclude(JsonInclude.Include.NON_NULL) String outputSpecKey,
			@JsonInclude(JsonInclude.Include.NON_NULL) String equivalentUnit,
			@JsonInclude(JsonInclude.Include.NON_NULL) String equivalentQuantity,
			@JsonInclude(JsonInclude.Include.NON_NULL) String releasedQuantity,
			@JsonInclude(JsonInclude.Include.NON_NULL) String supplyConsumedQuantity,
			@JsonInclude(JsonInclude.Include.NON_NULL) String releasedEquivalentQuantity,
			@JsonInclude(JsonInclude.Include.NON_NULL) String remainderFingerprint,
			@JsonInclude(JsonInclude.Include.NON_NULL) ReleasedInput releasedInput, List<Share> shares,
			@JsonInclude(JsonInclude.Include.NON_NULL) String splitClosureStatus,
			@JsonInclude(JsonInclude.Include.NON_NULL) PreviousSplitHandover previousSplitHandover) {
	}

	/**
	 * 前次分收已全部红回、仓库关单并由原申请人解除占用的原件回证。
	 *
	 * @param requestId 前次 MES 交仓原号，可回查该原单
	 * @param holdId 前次 MES 预约主键，按原文本返回
	 * @param warehouseCode 前次实际收货仓编码，可与本次目标仓不同
	 * @param warehouseNoticeId 前次 WMS 通知主键，按原文本返回
	 * @param receiptCount 前次已全部正式红回的实收笔数，至少一笔
	 * @param canceledAt 仓库正式关闭前次分收通知的时间，含偏移
	 * @param releasedAt MES 原申请人解除前次预约占用的时间，含偏移
	 */
	@JsonIgnoreProperties(ignoreUnknown = true)
	public record PreviousSplitHandover(String requestId, String holdId, String warehouseCode, String warehouseNoticeId,
			int receiptCount, String canceledAt, String releasedAt) {
	}

	/**
	 * 当前产出所用的直接投入及分配份额。上游放行的完整分配由交仓凭证另行返回。
	 *
	 * @param allocationId 原分配边
	 * @param inputId 原投入主键
	 * @param sourceStockId 实际母件库存行
	 * @param sourceReportId 实际母件原报工，正式放行直接投入时为空
	 * @param outFlowId 本笔母件扣减流水
	 * @param sourceIdentifier 母件实物标识
	 * @param sourceBatch 原库存批次
	 * @param sourceUnit 原投入记账单位
	 * @param inputQuantity 母件投入实际量，以来源单位计
	 * @param equivalentQuantity 分到本产出的共同当量。历史同物料回执使用产出单位
	 * @param sourceFingerprint 实际投入原来源摘要
	 * @param qualityOriginCaseId 直接投入所属原质量案，仅再次转换有值
	 * @param qualityReleaseReceiptId 直接投入的原放行永久回执，仅再次转换有值
	 * @param sourceBirthFlowId 直接投入实际放行入库流水，仅再次转换有值
	 */
	public record Share(String allocationId, String inputId, String sourceStockId, String sourceReportId, String outFlowId,
			String sourceIdentifier, String sourceBatch, String sourceUnit, String inputQuantity, String equivalentQuantity,
			String sourceFingerprint,
			@JsonInclude(JsonInclude.Include.NON_NULL) String qualityOriginCaseId,
			@JsonInclude(JsonInclude.Include.NON_NULL) String qualityReleaseReceiptId,
			@JsonInclude(JsonInclude.Include.NON_NULL) String sourceBirthFlowId) {
	}

	/**
	 * 按原号查询结果。无原单也须显式返回 found=false，避免用传输异常冒充未办理。
	 *
	 * @param found 当前实际组织能否找到该原号
	 * @param receipt 原号的真实业务回执，未匹配时为空
	 */
	public record Lookup(boolean found, Receipt receipt) {
	}

	/**
	 * 当前实际放行子库存可供交仓的真实余量及剩余来源。
	 *
	 * @param stockId 本次余量所属库存
	 * @param qualityCaseId 原质量案
	 * @param qualityReleaseReceiptId 该子库存的原放行回执
	 * @param birthFlowId 原放行入库流水
	 * @param quantity 本次可交实物余量，使用原库存单位
	 * @param unit 实际库存单位
	 * @param releasedQuantity 该子库存的原放行实物量
	 * @param supplyConsumedQuantity 经正式供料和异岗撤料核得本行的净出库量
	 * @param releasedEquivalentQuantity 原放行量的共同当量，联产适用
	 * @param outputSpecKey 原产出规格，联产适用
	 * @param equivalentUnit 余量来源的共同当量单位，联产适用
	 * @param equivalentQuantity 本次余量折合共同当量，联产适用
	 * @param remainderFingerprint 当前余量及来源原件摘要，提交时须重核
	 * @param executionId 产生当前后继库存的再次转换，仅后继放行余量预览返回
	 * @param outputId 产生当前后继库存的实际产出，仅后继放行余量预览返回
	 * @param releasedInput 本次再次转换的上游放行及原分配，早期交仓方式省略
	 * @param shares 本次余量可交的各真实来源份额
	 * @param previousSplitHandover 已核同一库存的前次分收关单及解占凭证，适用时返回
	 */
	@JsonIgnoreProperties(ignoreUnknown = true)
	public record RemainderPreview(String stockId, String qualityCaseId, String qualityReleaseReceiptId, String birthFlowId,
			String quantity, String unit, String releasedQuantity, String supplyConsumedQuantity,
			@JsonInclude(JsonInclude.Include.NON_NULL) String releasedEquivalentQuantity,
			@JsonInclude(JsonInclude.Include.NON_NULL) String outputSpecKey,
			@JsonInclude(JsonInclude.Include.NON_NULL) String equivalentUnit,
			@JsonInclude(JsonInclude.Include.NON_NULL) String equivalentQuantity, String remainderFingerprint,
			@JsonInclude(JsonInclude.Include.NON_NULL) String executionId,
			@JsonInclude(JsonInclude.Include.NON_NULL) String outputId,
			@JsonInclude(JsonInclude.Include.NON_NULL) ReleasedInput releasedInput, List<Share> shares,
			@JsonInclude(JsonInclude.Include.NON_NULL) PreviousSplitHandover previousSplitHandover) {
	}

	/**
	 * 当前库存的余量核验结果，旧库不返回。
	 *
	 * @param code 本次核验结果，READY 表示可确认，其余值描述占用、待撤料或来源待核
	 * @param preview 核验通过时返回当前余额和来源
	 */
	public record RemainderAvailability(String code, RemainderPreview preview) {
	}

	/**
	 * 转换放行库存的原供撤凭证及账面余量。所有数量以原库存单位计，原放行份额使用共同当量。
	 *
	 * @param stockId 当前实际放行库存
	 * @param qualityReleaseReceiptId 该库存的原质量放行回执
	 * @param birthFlowId 原放行入库流水
	 * @param unit 原库存单位
	 * @param releasedQuantity 原放行实物量
	 * @param stockQuantity 原库存行当前实际结存
	 * @param supplyBalanceQuantity 按原放行量、正式投料及已过账撤料算出的结存
	 * @param suppliedQuantity 累计正式供料量
	 * @param withdrawnQuantity 已过账撤料量
	 * @param usedQuantity 各笔投料已耗量，已经计入供料
	 * @param unusedQuantity 各笔投料净未耗量，可申请撤料的具体数量沿原投料复核
	 * @param shareUnit 原各份放行对应的共同当量单位，普通放行使用库存单位
	 * @param originalShares 原放行的逐份来源及当量
	 * @param supplies 同一原放行子库存实际供料和撤料明细
	 */
	public record SupplyReconciliation(String stockId, String qualityReleaseReceiptId, String birthFlowId, String unit,
			String releasedQuantity, String stockQuantity, String supplyBalanceQuantity, String suppliedQuantity,
			String withdrawnQuantity, String usedQuantity, String unusedQuantity, String shareUnit, List<Share> originalShares,
			List<SupplyEntry> supplies) {
	}

	/**
	 * 原派工投料及独立撤料回执。各项数量均采用原放行库存计量单位。
	 *
	 * @param supplyId 原放行供料凭证
	 * @param requestId 原供料请求号
	 * @param feedId 实际工位投料主键
	 * @param outFlowId 本次投料的库存出库流水
	 * @param taskCode 接料工单号
	 * @param arrangeCode 接料派工号
	 * @param quantity 原供料量
	 * @param usedQuantity 当前工位已耗量
	 * @param withdrawnQuantity 该笔已通过异岗复核并过账的撤料量
	 * @param unusedQuantity 减去已耗与已过账撤料后的投料未耗量
	 * @param withdrawals 该笔出库对应的已过账原撤料申请
	 * @param consumption 原生产凭证核定的净耗及历史待核数量，旧服务省略
	 */
	public record SupplyEntry(String supplyId, String requestId, String feedId, String outFlowId,
			String taskCode, String arrangeCode, String quantity, String usedQuantity, String withdrawnQuantity,
			String unusedQuantity, List<SupplyWithdrawal> withdrawals,
			@JsonInclude(JsonInclude.Include.NON_NULL) ConsumptionAttribution consumption) {
	}

	/**
	 * 同笔正式投料的生产实耗核对，所有数量均采用放行库存单位。
	 *
	 * @param attributionMode FROZEN_POOL 为正式过账冻结份额，LEGACY 为历史供料待核
	 * @param provenNetQuantity 有实际生产凭证和冻结来源份额的净耗量
	 * @param unassignedUsedQuantity 现有投料已耗中仍无逐份原凭证的数量
	 * @param reports 可核到原生产报工和恢复记录的逐笔实耗
	 */
	public record ConsumptionAttribution(String attributionMode, String provenNetQuantity,
			String unassignedUsedQuantity, List<ConsumptionReport> reports) {
	}

	/**
	 * 同一原报工从此笔投料实耗及更正的连续凭证。
	 *
	 * @param reportId 接收派工的原报工主键
	 * @param reportKind GOOD 为良品，NG 为生产不良
	 * @param quantity 原耗量，采用放行库存单位
	 * @param restoredQuantity 经原纠正累计已恢复的数量
	 * @param netQuantity 原耗减去实际恢复后的数量
	 * @param sources 原放行分配中本次实际记账的各份额
	 * @param restorations 撤销、更正及独立恢复的真实原账
	 */
	public record ConsumptionReport(String reportId, String reportKind, String quantity, String restoredQuantity,
			String netQuantity, List<ConsumptionSource> sources, List<ConsumptionRestoration> restorations) {
	}

	/**
	 * 原放行分配对一笔实耗的记账份额。实物追溯仍保留完整上游来源集合。
	 *
	 * @param allocationId 原放行对应的转换分配主键
	 * @param sourceReportId 原分配的上游生产报工
	 * @param sourceStockId 原分配的上游库存主键
	 * @param unit 本次放行分配用于守恒的共同当量单位
	 * @param quantity 原耗入账当量
	 * @param restoredQuantity 本份累计实际恢复量
	 * @param netQuantity 本份当前有效实耗量
	 */
	public record ConsumptionSource(String allocationId, String sourceReportId, String sourceStockId, String unit,
			String quantity, String restoredQuantity, String netQuantity) {
	}

	/**
	 * 对此笔实际投料和原报工发生的逆向恢复凭证。
	 *
	 * @param restorationId 原恢复或数量纠正分录主键
	 * @param reversalId 负责本次过账的原审批或恢复原单主键
	 * @param quantity 原审批准许实际恢复的数量，采用放行库存单位
	 * @param requestId 原业务可回查的请求号，按原凭证可能为空
	 */
	public record ConsumptionRestoration(String restorationId, String reversalId, String quantity,
			@JsonInclude(JsonInclude.Include.NON_NULL) String requestId) {
	}

	/**
	 * 从同笔投料退回原放行库存的实际入账凭证。
	 *
	 * @param withdrawalId 原撤料申请主键
	 * @param requestId 原撤料请求号
	 * @param inFlowId 已过账的撤料入库流水
	 * @param quantity 实际退回原库存的数量
	 */
	public record SupplyWithdrawal(String withdrawalId, String requestId, String inFlowId, String quantity) {
	}

	/**
	 * 精确库存行最近交仓历史。
	 *
	 * @param available 交仓目录是否已安装且就绪
	 * @param reentryAvailable 再次交仓的存储能力是否就绪，实际原件和前次冲销仍在提交时核对
	 * @param ngReleaseAvailable 转换不良放行库存对应交仓目录是否已就绪，库存资格仍须正式核验
	 * @param jointOutputAvailable 联产实际物料及当量的交仓、实收和红冲保护已就绪，旧库省略
	 * @param descendantAvailable 再次转换后继产物的双边交仓目录是否就绪，旧库省略
	 * @param remainderPreview 实际库存的可交余量，无法给出可靠余量时省略
	 * @param remainderStatus 当前放行子库存余额证据状态，普通库存及旧库可空
	 * @param supplyReconciliationAvailable 当前库存存在可核查的原供料记录，旧库仍沿待核余量提示
	 * @param splitReentryAvailable 当前库存已核前次分收完结且本次可交余量已就绪时返回 true，其余省略
	 * @param previousSplitHandover 本次余量预览关联的前次分收关单及解占凭证，适用时返回
	 * @param receipts 当前实际库存的回执行，最多 50 条
	 */
	public record History(boolean available, boolean reentryAvailable, boolean ngReleaseAvailable,
			@JsonInclude(JsonInclude.Include.NON_NULL) Boolean jointOutputAvailable,
			@JsonInclude(JsonInclude.Include.NON_NULL) Boolean descendantAvailable,
			@JsonInclude(JsonInclude.Include.NON_NULL) RemainderPreview remainderPreview,
			@JsonInclude(JsonInclude.Include.NON_NULL) String remainderStatus,
			@JsonInclude(JsonInclude.Include.NON_NULL) Boolean supplyReconciliationAvailable,
			@JsonInclude(JsonInclude.Include.NON_NULL) Boolean splitReentryAvailable,
			@JsonInclude(JsonInclude.Include.NON_NULL) PreviousSplitHandover previousSplitHandover, List<Receipt> receipts) {
	}
}
