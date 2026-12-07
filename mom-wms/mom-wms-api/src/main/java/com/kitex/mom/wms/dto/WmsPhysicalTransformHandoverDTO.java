package com.kitex.mom.wms.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.kitex.mom.wms.dto.WmsOrganizationTransferDTO.OrganizationTransferView;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 转换产出交仓、实收和红冲的仓库合同。 */
public final class WmsPhysicalTransformHandoverDTO {

	private WmsPhysicalTransformHandoverDTO() {
	}

	/** @param warehouseCode 申请已冻结的实际接收仓编码 */
	public record Warehouse(@Schema(description = "原交仓申请的实际接收仓") String warehouseCode) {
	}

	/**
	 * @param warehouseCode 申请已冻结的实际接收仓编码
	 * @param reason 原仓核实后填写的未收作废或分收关单原因
	 */
	public record Cancellation(@Schema(description = "原交仓申请的实际接收仓") String warehouseCode,
			@Schema(description = "原通知实际关闭原因") String reason) {
	}

	/**
	 * @param warehouseCode 原交仓申请的实际接收仓编码
	 * @param siteCode 原仓内本次真实入库库位编码
	 * @param identifier 仓管实扫的转换产出标识，须与原执行标识相同
	 * @param containerCode 实际接收容器，仓库要求使用容器时必填
	 */
	public record ReceiptPosting(@Schema(description = "原申请的实际接收仓") String warehouseCode,
			@Schema(description = "实际入库库位") String siteCode,
			@Schema(description = "本次实扫转换产出标识") String identifier,
			@Schema(description = "实际接收容器，可空") String containerCode) {
	}

	/**
	 * 首笔分次实收的只读预览。来源份额使用原交仓结构，预览本身不形成实收凭证。
	 * @param requestId MES 永久交仓原号
	 * @param holdId 原交仓占用主键
	 * @param stockId 原转换放行库存主键
	 * @param warehouseCode 已授权的原实际接收仓
	 * @param identifier 原转换产出的实物标识
	 * @param materialCode 原转换产出物料编码
	 * @param unit 原库存的记账单位
	 * @param originFingerprint 原交仓冻结来源摘要
	 * @param reservedQuantity 本轮预约实物总量，按原单位的正十进制文本
	 * @param quantity 本次预览实物量，按原单位的正十进制文本
	 * @param equivalentUnit 来源份额使用的共同当量单位
	 * @param equivalentQuantity 本次预览的共同当量，使用正十进制文本
	 * @param shares 本次预览的逐边份额，按原交仓顺序保留全部来源身份
	 */
	@Schema(description = "转换交仓首笔分次实收只读预览")
	public record FirstSplitPreview(String requestId, String holdId, String stockId, String warehouseCode,
			String identifier, String materialCode, String unit, String originFingerprint, String reservedQuantity,
			String quantity, String equivalentUnit, String equivalentQuantity, List<JsonNode> shares) {
	}

	/** 一笔实际分收的确认正文。断线后沿同一请求原号和原正文查回证。 */
	public record SplitPosting(@Schema(description = "原交仓单的实际接收仓") String warehouseCode,
			@Schema(description = "本笔分收的永久请求原号") String receiptRequestId,
			@Schema(description = "实际接收库位编码") String siteCode,
			@Schema(description = "实际接收容器编码，可空") String containerCode,
			@Schema(description = "现场实扫的原产出条码") String identifier,
			@Schema(type = "string", description = "本笔实收量，按原库存单位的精确十进制文本") JsonNode quantity,
			@Schema(type = "string", description = "本次确认时看到的待收余额，按原库存单位的精确十进制文本") JsonNode expectedBefore,
			@Schema(description = "原交仓冻结来源摘要") String originFingerprint) {
	}

	/** 申请整笔红冲已选分收，复核前不改变任何库存。 */
	public record SplitReversalApplication(@Schema(description = "原分收的实际接收仓") String warehouseCode,
			@Schema(description = "本笔红冲申请的永久请求原号") String reversalRequestId,
			@Schema(description = "申请整笔红冲该分收的原因") String reason) {
	}

	/** 分收回证以本笔物理流水为准，数量字段均为十进制文本。 */
	public record SplitReceipt(@Schema(description = "本笔实收主键") String receiptId,
			@Schema(description = "本笔实收的永久请求原号") String receiptRequestId,
			@Schema(description = "所属交仓申请原号") String requestId,
			@Schema(description = "原交仓占用主键") String holdId,
			@Schema(description = "实际仓受理通知主键") String noticeId,
			@Schema(description = "本笔扣量的原 MES 放行库存主键") String stockId,
			@Schema(description = "原实际接收仓编码") String warehouseCode,
			@Schema(description = "本笔实收库位编码") String siteCode,
			@Schema(description = "本笔实收容器编码，可空") String containerCode,
			@Schema(description = "本笔实扫原产出标识") String identifier,
			@Schema(description = "同一交仓原单的本笔实收顺序") Integer sequenceNo,
			@Schema(description = "本笔实收量，按原库存单位") String quantity,
			@Schema(description = "原库存量的计量单位") String unit,
			@Schema(description = "本笔实收前的待收余额，按原库存单位") String beforeQuantity,
			@Schema(description = "本笔实收后的待收余额，按原库存单位") String remainingQuantity,
			@Schema(description = "来源份额的共同当量单位") String equivalentUnit,
			@Schema(description = "本笔实收量换算的共同当量") String equivalentQuantity,
			@Schema(description = "本笔实收实际分配份额，沿原冻结来源顺序") List<JsonNode> shares,
			@Schema(description = "原交仓冻结来源摘要") String originFingerprint,
			@Schema(description = "实际办理本笔实收的仓管员主键") String receivedById,
			@Schema(description = "本笔正式过账时间") String receivedAt,
			@Schema(description = "本笔标准入库单号") String billNo,
			@Schema(description = "本笔实际仓库入库流水主键") String wmsInFlowId,
			@Schema(description = "本笔实际 MES 原库存扣减流水主键") String mesOutFlowId,
			@Schema(description = "列表显示的原红冲凭证，可空；历次申请可按原号查回") SplitReversalView reversal) {
	}

	/** 红冲只恢复所选实收的原量和份额，申请、驳回与撤回不会生成库存流水。 */
	public record SplitReversalView(@Schema(description = "本笔红冲申请主键") String id,
			@Schema(description = "所属交仓申请原号") String requestId,
			@Schema(description = "红冲申请的永久请求原号") String reversalRequestId,
			@Schema(description = "被本申请引用的原实收主键") String receiptId,
			@Schema(description = "被本申请引用的实收请求原号") String receiptRequestId,
			@Schema(description = "原交仓占用主键") String holdId,
			@Schema(description = "原实收的实际接收仓编码") String warehouseCode,
			@Schema(description = "本次申请恢复的原实收量，按原库存单位") String quantity,
			@Schema(description = "原库存量的计量单位") String unit,
			@Schema(description = "整笔继承的原实收来源份额，使用原共同当量单位") List<JsonNode> shares,
			@Schema(description = "红冲处理状态 PENDING、POSTED、REJECTED、WITHDRAWN") String status,
			@Schema(description = "原申请理由") String reason,
			@Schema(description = "原申请人主键") String applicantId,
			@Schema(description = "原申请时间") String appliedAt,
			@Schema(description = "实际复核人或撤回人主键，待处理时为空") String reviewedById,
			@Schema(description = "作出处理决定的时间，待处理时为空") String reviewedAt,
			@Schema(description = "复核或撤回原因，待处理时为空") String reviewReason,
			@Schema(description = "红冲标准出库单号，未过账时为空") String billNo,
			@Schema(description = "第一条实际仓库出库流水主键，未过账时为空") String wmsOutFlowId,
			@Schema(description = "实际 MES 恢复入库流水主键，未过账时为空") String mesReturnFlowId,
			@Schema(description = "红冲过账前待收余额，按原库存单位，未过账时为空") String beforeQuantity,
			@Schema(description = "红冲过账后待收余额，按原库存单位，未过账时为空") String remainingQuantity,
			@Schema(description = "多份复位库存的冻结原件及其出库凭证，单条模式为空")
			List<SplitReversalStockRow> warehouseStockRows) {
	}

	/** 一笔异岗红冲中的实际原位库存及对应出库凭证。未过账时只返回冻结原件。 */
	public record SplitReversalStockRow(@Schema(description = "本次核定并实际扣减的仓库库存主键") String stockId,
			@Schema(description = "该库存按原实收计量单位记录的数量，使用十进制文本") String quantity,
			@Schema(description = "该份归还实物所在的原接收库位") String siteCode,
			@Schema(description = "该份归还实物所在的原接收容器，可空") String containerCode,
			@Schema(description = "该份实际扣减对应的标准出库明细主键，未过账时为空") String warehouseOutDetailId,
			@Schema(description = "该份实际扣减对应的仓库出库流水主键，未过账时为空") String wmsOutFlowId) {
	}

	/** 同一原交仓单与实际分收进度。计量字段使用原库存单位的精确十进制文本。 */
	public record SplitPage(@Schema(description = "MES 原交仓申请原号") String requestId,
			@Schema(description = "原交仓占用主键") String holdId,
			@Schema(description = "原 MES 放行库存主键") String stockId,
			@Schema(description = "当前有权查看的实际接收仓编码") String warehouseCode,
			@Schema(description = "原转换产出的实物标识") String identifier,
			@Schema(description = "原转换产出的物料编码") String materialCode,
			@Schema(description = "原库存计量单位") String unit,
			@Schema(description = "原交仓冻结来源摘要") String originFingerprint,
			@Schema(description = "原预约量") String reservedQuantity,
			@Schema(description = "计入已批准红冲后的待收余额") String remainingQuantity,
			@Schema(description = "累计实际收货扣除已过账红冲后的净收数量") String netReceivedQuantity,
			@Schema(description = "本页原始分收回证，保留已红冲的原记录") List<SplitReceipt> records,
			@Schema(description = "原单分收回证总数") Integer total,
			@Schema(description = "当前人员是否拥有本仓实收岗位权限") boolean canReceive,
			@Schema(description = "当前人员是否拥有本仓红冲申请岗位权限") boolean canApplyReverse,
			@Schema(description = "当前人员是否拥有本仓红冲复核岗位权限") boolean canReviewReverse,
			@Schema(description = "当前访问者的已认证真实人员主键，用于识别原申请人") String actorId,
			@Schema(description = "是否已部署逐笔分收的在库流向与原位复核") boolean splitLineageReady,
			@Schema(description = "分收流程状态，OPEN 为办理中，WMS_CLOSED 为仓库已关单，RELEASED 为 MES 已解除") String state,
			@Schema(description = "原通知目前是否还有可收余量，历史关单返回 false") boolean acceptsReceipts,
			@Schema(description = "分收原通知的关单资格及实际关闭回执，无分收履历时为空") SplitClosure closure,
			@Schema(description = "本仓有权关闭且本原件已具备关闭条件") boolean canClose) {
	}

	/** 原仓关闭与 MES 解除使用原来两张单据。历史数量按原单位传十进制文本。 */
	public record SplitClosure(@Schema(description = "当前关单状态，READY_TO_CLOSE、BLOCKED、WMS_CLOSED、RELEASED") String state,
			@Schema(description = "原库存和子单核对结果代码") String code,
			@Schema(description = "原通知已经实际分收的凭证数") Integer receiptCount,
			@Schema(description = "已实际过账归还的分收笔数") Integer postedReverseCount,
			@Schema(description = "待复核的红冲申请笔数") Integer pendingReverseCount,
			@Schema(description = "原交仓预约量") String reservedQuantity,
			@Schema(description = "可关单时已核足额归还的实物量，其他状态可空") String remainingQuantity,
			@Schema(description = "MES 原交仓永久原号") String requestId,
			@Schema(description = "原收货仓库编码") String warehouseCode,
			@Schema(description = "MES 原占用主键") String holdId,
			@Schema(description = "WMS 原受理及实际关闭凭证主键") String noticeId,
			@Schema(description = "MES 原实物库存主键") String stockId,
			@Schema(description = "原库存计量单位") String unit,
			@Schema(description = "原交仓冻结来源摘要") String originFingerprint,
			@Schema(description = "仓库实际关闭时间，可空") String canceledAt,
			@Schema(description = "仓库实际关闭人主键，可空") String canceledById,
			@Schema(description = "原仓关闭原因，可空") String cancelReason,
			@Schema(description = "MES 实际解除时间，可空") String releasedAt,
			@Schema(description = "MES 原申请人实际解除的人员主键，可空") String releasedById,
			@Schema(description = "MES 实际解除占用原因，可空") String releaseReason) {
	}

	/** 原实收所在仓可证明的当前库存。数量按原收货单位以十进制文本传输。 */
	public record SplitLineageStock(@Schema(description = "本笔实收或真实后继库存主键") String stockId,
			@Schema(description = "当前实际在库库位") String siteCode,
			@Schema(description = "当前在库容器，无容器时为空") String containerCode,
			@Schema(description = "该库存当前可查的实物数量") String quantity,
			@Schema(description = "与本笔实收相同的实际计量单位") String unit,
			@Schema(description = "当前质量状态原值") String qualityStatus) {
	}

	/** 从本笔出生库存出发的一条原单记录。没有独立库存流水的原单只返回移动单主键。 */
	public record SplitLineageMovement(@Schema(description = "原入库、移位、复位或红冲记录主键") String id,
			@Schema(description = "原实收 ROOT_RECEIPT、移位 SITE_MOVE、正式复位 SITE_RETURN 或红冲 REVERSAL") String kind,
			@Schema(description = "仓库可查询的原入库、移位、复位或红冲单号") String billNo,
			@Schema(description = "本笔正式复位针对的原移位明细主键，其他记录为空") String returnOfMovementId,
			@Schema(description = "实际库存流水主键，可空") String flowId,
			@Schema(description = "库存流水记录中的来源流水主键，可空") String sourceFlowId,
			@Schema(description = "实际扣减库存主键，原实收时为空") String fromStockId,
			@Schema(description = "实际承接库存主键，红冲出仓时为空") String toStockId,
			@Schema(description = "实际出发库位，原实收时为空") String fromSiteCode,
			@Schema(description = "实际承接库位，红冲出仓时为空") String siteCode,
			@Schema(description = "原记录中的实物数量，使用十进制文本") String quantity,
			@Schema(description = "原收货计量单位") String unit,
			@Schema(description = "实际库存记账或移动时间") String occurredAt) {
	}

	/** 分收原件流向。红冲资格按当前可核对的实物给出，岗位权限仍在正式办理时重新校验。 */
	public record SplitLineage(@Schema(description = "原交仓永久原号") String requestId,
			@Schema(description = "本笔分收永久原号") String receiptRequestId,
			@Schema(description = "本笔分收凭证主键") String receiptId,
			@Schema(description = "原 MES 交仓占用主键") String holdId,
			@Schema(description = "当前可查看的原接收仓编码") String warehouseCode,
			@Schema(description = "本笔原实收数量，使用十进制文本") String quantity,
			@Schema(description = "本笔原实收计量单位") String unit,
			@Schema(description = "原位、已复位、移位待办理、证据待核对或已红冲") String status,
			@Schema(description = "当前实物是否具备提交红冲复核的条件") boolean canReverse,
			@Schema(description = "当前状态和实物核对原因") List<String> reasons,
			@Schema(description = "本仓内可证明的当前库存") List<SplitLineageStock> currentStocks,
			@Schema(description = "从本笔出生到后续在库或红冲的本仓原单记录") List<SplitLineageMovement> movements,
			@Schema(description = "是否存在本仓查询范围外的路径") boolean restricted,
			@Schema(description = "是否超过单次可证明的流向规模") boolean truncated) {
	}

	/** 以仓库端生成的稳定原号申请整笔红冲。 */
	public record ReversalApplication(@Schema(description = "原实收的实际接收仓") String warehouseCode,
			@Schema(description = "红冲申请唯一原号") String requestId,
			@Schema(description = "红冲申请原因") String reason) {
	}

	/** 复核时使用原红冲单号，批准、驳回或申请人撤回均保留办理原因。 */
	public record ReversalDecision(@Schema(description = "原实收的实际接收仓") String warehouseCode,
			@Schema(description = "红冲处理动作", allowableValues = {"POST", "REJECT", "WITHDRAW"}) String action,
			@Schema(description = "复核或撤回原因") String reason) {
	}

	/**
	 * @param id 红冲记录主键
	 * @param requestId 仓端生成的红冲请求原号
	 * @param handoverRequestId MES 交仓原号
	 * @param receiptId 本轮实收凭证主键
	 * @param warehouseCode 实际接收仓
	 * @param status 待复核、已红冲、驳回或撤回
	 * @param applicantId 申请人主键
	 * @param applicantAccount 申请人账号
	 * @param requestedAt 申请时间
	 * @param reason 申请原因
	 * @param reviewedById 实际处理人主键
	 * @param reviewedAccount 实际处理人账号
	 * @param reviewedAt 实际处理时间
	 * @param reviewReason 复核或撤回原因
	 * @param quantity 原实收整笔补偿量，使用十进制文本
	 * @param unit 实收记账单位
	 * @param billNo 红冲对应的 WMS 出库单号
	 * @param wmsOutFlowId WMS 红冲的首条流水主键
	 * @param mesReturnFlowId MES 原库存返还流水主键
	 * @param warehouseStockRows 实物复位后按本仓实际库存冻结的扣减明细，未流转原单可空
	 * @param returnMoveIds 证明原份额回位的正式移库复位明细主键，未涉及移库时可空
	 * @param returnRelabelIds 证明标签已恢复的同一实物正式换码撤销主键，未涉及换码时可空
	 * @param qualityOperationIds 证明本仓同源库存隔离和正式释放的库存操作主键，未涉及质量处置时可空
	 * @param allocationFlowIds 同一实收正式发出和回仓后，原实收仓可见的调拨流水主键，未跨仓时可空
	 * @param outputSpecKey 原联产工程规格，旧转换回执省略
	 * @param equivalentUnit 来源核账的共同当量单位
	 * @param equivalentQuantity 本次实收及红冲原份额的共同当量
	 * @param releasedInput 再次转换的实际放行投入和上游分配，通常为空
	 * @param releasedQuantity 本实物的原质量放行数量，按实际单位
	 * @param supplyConsumedQuantity 已经正式供出且未撤回的净量，按实际单位
	 * @param releasedEquivalentQuantity 原放行量折算的共同当量，仅联产适用
	 * @param remainderFingerprint 本轮冻结的交仓余量及来源摘要
	 */
	@JsonIgnoreProperties(ignoreUnknown = true)
	public record ReversalView(String id, String requestId, String handoverRequestId, String receiptId,
			String warehouseCode, String status, String applicantId, String applicantAccount, String requestedAt,
			String reason, String reviewedById, String reviewedAccount, String reviewedAt, String reviewReason,
			String quantity, String unit, String billNo, String wmsOutFlowId, String mesReturnFlowId,
			List<ReversalStock> warehouseStockRows, List<String> returnMoveIds, List<String> returnRelabelIds,
			List<String> qualityOperationIds, List<String> allocationFlowIds,
			@JsonInclude(JsonInclude.Include.NON_NULL) String outputSpecKey,
			@JsonInclude(JsonInclude.Include.NON_NULL) String equivalentUnit,
			@JsonInclude(JsonInclude.Include.NON_NULL) String equivalentQuantity,
			@JsonInclude(JsonInclude.Include.NON_NULL) String releasedQuantity,
			@JsonInclude(JsonInclude.Include.NON_NULL) String supplyConsumedQuantity,
			@JsonInclude(JsonInclude.Include.NON_NULL) String releasedEquivalentQuantity,
			@JsonInclude(JsonInclude.Include.NON_NULL) String remainderFingerprint,
			@JsonInclude(JsonInclude.Include.NON_NULL) ReleasedInput releasedInput) {
	}

	/**
	 * @param stockId 仓内复位后，冻结并实际扣回的库存行主键
	 * @param quantity 本行实际扣回数量，按原实收单位使用十进制文本
	 * @param siteCode 已复位的实际原库位
	 * @param containerCode 已核原容器，散货可空
	 * @param outDetailId 对应的红冲出库明细主键，未过账时为空
	 * @param outFlowId 对应的仓库负向流水主键，未过账时为空
	 */
	@JsonIgnoreProperties(ignoreUnknown = true)
	public record ReversalStock(String stockId, String quantity, String siteCode, String containerCode,
			String outDetailId, String outFlowId) {
	}

	/**
	 * @param requestId MES 永久交仓原号
	 * @param holdId MES 源库存占用主键
	 * @param stockId 实际转换产出库存主键
	 * @param outputId 直接合格或待判后放行的原转换输出主键
	 * @param executionId 原转换执行主键
	 * @param warehouseCode 实际目标仓编码
	 * @param materialCode 原转换产出物料编码
	 * @param unit 原转换产出的记账单位
	 * @param identifier 原转换产出实物标识
	 * @param batch 冻结的原转换产出批次，可空
	 * @param quantity 按原单位记录的正数十进制文本
	 * @param status MES 原库存状态，含红冲后的原号状态
	 * @param warehouseStatus 仓库交接、实收或红冲状态
	 * @param warehouseNoticeId WMS 专用交仓凭证主键，未受理时为空
	 * @param preparedById MES 申请岗位实际人员主键
	 * @param preparedAt MES 登记原交仓占用时间
	 * @param releasedAt MES 凭原回执释放时间，未释放时为空
	 * @param acceptedAt 仓库办理受理时间，未受理时为空
	 * @param canceledAt 仓库作废未收通知或关闭全部红回的分收通知的时间
	 * @param releaseReason MES 原号释放原因
	 * @param cancelReason 原仓办理关闭的原因
	 * @param receiptId 转换专用实际入库回执主键，未过账时为空
	 * @param inBillId WMS 实际入库单主键
	 * @param inBillNo WMS 实际入库单号
	 * @param wmsStockId WMS 入库新库存主键
	 * @param wmsInFlowId WMS 实际入库流水主键
	 * @param mesOutFlowId MES 交仓扣减的实际出库流水主键
	 * @param siteCode 实际入库库位编码
	 * @param containerCode 实际入库容器，可空
	 * @param receivedAt 实际过账时间
	 * @param receivedById 实际过账人员主键
	 * @param reversalState 当前关联的红冲状态
	 * @param reversalRequestId 当前关联的红冲请求原号
	 * @param reversalApplicantId 红冲申请人主键
	 * @param reversalReason 红冲申请原因
	 * @param reversalReviewReason 红冲复核或撤回原因
	 * @param reversalId 红冲记录主键
	 * @param reversalBillNo WMS 实际红冲出库单号
	 * @param wmsOutFlowId WMS 红冲流水主键
	 * @param mesReturnFlowId MES 原库存返还流水主键
	 * @param reversedAt 实际红冲过账时间
	 * @param reversedById 实际红冲复核人员主键
	 * @param handoverRound 同一转换产出的交仓轮次，从 1 起；未安装分轮的旧库可空
	 * @param previousHandoverRequestId 本轮依据的上轮交仓原号，首轮为空
	 * @param previousReceiptId 上轮实际入库回执主键，首轮为空
	 * @param previousReversalId 上轮已过账红冲记录主键，首轮为空
	 * @param previousReversalBillNo 上轮 WMS 红冲出库单号，首轮为空
	 * @param originType 已质量放行的转换不良为 TRANSFORM_NG_RELEASE，直接合格产出省略
	 * @param qualityCaseId 异岗放行的原质量案件主键
	 * @param qualityReleaseReceiptId 本实际库存行所属的具体放行回执主键
	 * @param outputSpecKey 在联产原工艺中冻结的产出规格，旧转换回执省略
	 * @param objectType 联产原生实物对象，供仓库对照原件标识管理规则
	 * @param equivalentUnit 来源核账的共同当量单位
	 * @param equivalentQuantity 此实收份额的共同当量文本
	 * @param releasedInput 再次转换的实际放行投入和上游分配，通常为空
	 * @param releasedQuantity 本实物的原质量放行数量，按实际单位
	 * @param supplyConsumedQuantity 已经正式供出且未撤回的净量，按实际单位
	 * @param releasedEquivalentQuantity 原放行量折算的共同当量，仅联产适用
	 * @param remainderFingerprint 本轮冻结的交仓余量及来源摘要
	 * @param shares 原执行中对应产出的实际来源份额
	 * @param reversal 复位后红冲的完整原号凭证，未流转原单可空
	 * @param canceledById 原仓实际关闭人主键，未关闭时为空
	 * @param releasedById MES 实际解除占用人主键，未解除时为空
	 */
	@JsonIgnoreProperties(ignoreUnknown = true)
	public record View(String requestId, String holdId, String stockId, String outputId, String executionId,
			String warehouseCode, String materialCode, String unit, String identifier, String batch, String quantity, String status,
			String warehouseStatus, String warehouseNoticeId, String preparedById, String preparedAt, String releasedAt, String acceptedAt,
			String canceledAt, String releaseReason, String cancelReason, String receiptId, String inBillId, String inBillNo,
			String wmsStockId, String wmsInFlowId, String mesOutFlowId, String siteCode, String containerCode,
			String receivedAt, String receivedById, String reversalState, String reversalRequestId,
			String reversalApplicantId, String reversalReason, String reversalReviewReason, String reversalId,
			String reversalBillNo, String wmsOutFlowId, String mesReturnFlowId, String reversedAt, String reversedById,
			Integer handoverRound, String previousHandoverRequestId, String previousReceiptId, String previousReversalId,
			String previousReversalBillNo,
			@JsonInclude(JsonInclude.Include.NON_NULL) String originType,
			@JsonInclude(JsonInclude.Include.NON_NULL) String qualityCaseId,
			@JsonInclude(JsonInclude.Include.NON_NULL) String qualityReleaseReceiptId,
			@JsonInclude(JsonInclude.Include.NON_NULL) String outputSpecKey,
			@JsonInclude(JsonInclude.Include.NON_NULL) String objectType,
			@JsonInclude(JsonInclude.Include.NON_NULL) String equivalentUnit,
			@JsonInclude(JsonInclude.Include.NON_NULL) String equivalentQuantity,
			@JsonInclude(JsonInclude.Include.NON_NULL) String releasedQuantity,
			@JsonInclude(JsonInclude.Include.NON_NULL) String supplyConsumedQuantity,
			@JsonInclude(JsonInclude.Include.NON_NULL) String releasedEquivalentQuantity,
			@JsonInclude(JsonInclude.Include.NON_NULL) String remainderFingerprint,
			@JsonInclude(JsonInclude.Include.NON_NULL) ReleasedInput releasedInput,
			List<JsonNode> shares, ReversalView reversal,
			@JsonInclude(JsonInclude.Include.NON_NULL) String canceledById,
			@JsonInclude(JsonInclude.Include.NON_NULL) String releasedById) {
	}

	/**
	 * 本次再次转换的实际放行投入。上游分配以原放行计量的共同当量为准。
	 *
	 * @param qualityOriginCaseId 原冻结投入所属质量案
	 * @param qualityReleaseReceiptId 形成直接投入库存的原放行回执
	 * @param sourceBirthFlowId 直接投入的原放行入库流水
	 * @param sourceExecutionId 形成原质量案的上游实际转换
	 * @param sourceOutputId 上游转换的原待判产出
	 * @param sourceOutputStockId 上游待判产出的隔离库存
	 * @param unit 本次实际投入的原生单位
	 * @param quantity 本次投入的完整放行量
	 * @param equivalentUnit 上游分配的共同当量单位
	 * @param equivalentQuantity 本份放行占用的上游共同当量
	 * @param shares 实际产生本份放行库存的上一代转换分配
	 * @param sourceStockId 实际消耗的放行子库存，多层追溯时返回
	 * @param parent 上一层实际放行投入，最早报工来源没有上一层
	 */
	public record ReleasedInput(String qualityOriginCaseId, String qualityReleaseReceiptId, String sourceBirthFlowId,
			String sourceExecutionId, String sourceOutputId, String sourceOutputStockId, String unit, String quantity,
			String equivalentUnit, String equivalentQuantity, List<ReleasedShare> shares,
			@JsonInclude(JsonInclude.Include.NON_NULL) String sourceStockId,
			@JsonInclude(JsonInclude.Include.NON_NULL) ReleasedInput parent) {
	}

	/**
	 * @param allocationId 上游正式转换分配边
	 * @param sourceStockId 上游报工实际投入库存
	 * @param sourceReportId 上游原报工，直接投入为放行库存时为空
	 * @param outFlowId 上游投入正式出库流水
	 * @param sourceUnit 上游库存单位
	 * @param equivalentQuantity 本份放行占用的上游分配当量
	 */
	public record ReleasedShare(String allocationId, String sourceStockId, String sourceReportId, String outFlowId,
			String sourceUnit, String equivalentQuantity) {
	}

	/**
	 * @param records 当前实际目标仓的原号清单
	 * @param total 同一权限范围的精确总数
	 */
	public record Records(List<View> records, long total) {
	}

	/**
	 * @param stockId 由该实收原件派生的实际库存行主键
	 * @param identifier 本行物料标识，按实际库存保存的原文
	 * @param siteCode 本行所属授权仓的实际库位
	 * @param quantity 该库存行当前数量，按原库存单位传输十进制文本
	 * @param unit 当前库存行的记账单位
	 * @param active 本行当前为有效库存，可作为当前数量证据
	 * @param qualityStatus 本行当前质量状态；历史记录可空
	 */
	public record LineageStock(String stockId, String identifier, String siteCode, String quantity, String unit,
			boolean active, String qualityStatus) {
	}

	/**
	 * @param id 该类型下的实际业务记录主键
	 * @param kind 库内移动、实际出库、质量变更、单件换码或红冲等业务证据类型
	 * @param quantity 可归属原件的实际变动量，沿用对应凭证的十进制文本
	 * @param unit 该凭证的实际记账单位
	 * @param fromStockId 移动或处置来源库存，未知或超出当前查询范围时为空
	 * @param toStockId 移动或拆分结果库存，未产生或超出当前查询范围时为空
	 * @param fromSiteCode 来源库位，仅限授权仓内
	 * @param toSiteCode 目标库位，仅限授权仓内
	 * @param occurredAt 实际业务证据的办理时间
	 * @param billNo 对应业务单号，记录无单据时可空
	 * @param oldBarcode 单件换码正式凭证中的原条码，其他业务证据为空或省略
	 * @param newBarcode 单件换码正式凭证中新生效的条码，其他业务证据为空或省略
	 * @param reversalOfRelabelId 撤销换码所对应的正向换码凭证主键，以长整数文本传输，仅在正式撤销记录中有值
	 */
	public record LineageMovement(String id, String kind, String quantity, String unit, String fromStockId,
			String toStockId, String fromSiteCode, String toSiteCode, String occurredAt, String billNo, String oldBarcode,
			String newBarcode, String reversalOfRelabelId) {
	}

	/**
	 * @param billId 正式普通调拨单主键
	 * @param billNo 正式普通调拨单号
	 * @param flowId 本仓实际出入库流水主键
	 * @param sourceFlowId 本流水对应的原发出或补扣流水主键；无可靠对应时为空
	 * @param stockId 本仓实际扣减或新建的库存行主键；历史无凭证时为空
	 * @param kind 正式原单动作，包括 ISSUE、RECEIVE、CANCEL_RETURN、OVER_ISSUE_ADJUST、OVER_ACCEPT 和 OVER_RETURN
	 * @param quantity 该动作在库存基本单位中的实际量，以十进制原文传输
	 * @param unit 该流水的库存基本单位
	 * @param siteCode 本仓记录的实际库位；历史缺失时为空
	 * @param occurredAt 本仓账记录的实际发生时间；历史缺失时为空
	 */
	public record AllocationEffect(String billId, String billNo, String flowId, String sourceFlowId, String stockId,
			String kind, String quantity, String unit, String siteCode, String occurredAt) {
	}

	/**
	 * @param truncated 已达到本仓授权侧的读取上限
	 * @param evidenceGap 本仓授权侧存在尚未核齐的实物证据
	 * @param transfers 当前凭证可证明的本仓普通调拨记录
	 */
	public record OrdinaryAllocationView(Boolean truncated, Boolean evidenceGap, List<AllocationEffect> transfers) {
	}

	/**
	 * @param requestId 所选交仓轮次的永久交仓原号
	 * @param receiptId 所选轮次实际入库凭证主键
	 * @param inBillNo 该凭证对应的标准入库单号
	 * @param originalQuantity 原实收数量，按实际库存单位传输十进制文本
	 * @param unit 原实收单位
	 * @param warehouseQuantity 本仓可核的当前存量；证据不足时为空
	 * @param restricted 当前仓可见范围以外仍可能有分支
	 * @param truncated 已达到可显示的证据条数或展开上限
	 * @param status 依据当前证据划分的查证类别，含原收货、移库、出库、质量、证据缺口或已红冲
	 * @param reasons 支持该类别的已核业务结果或查询限制
	 * @param stocks 实际同仓库存及其来源可核的库存行
	 * @param movements 同仓可追溯的实际作业凭证
	 * @param organizationTransfer 本仓经授权可核对的组织调拨发出、退回凭证；旧库或无权时为空
	 * @param ordinaryAllocation 按当前权限核对的本仓普通调拨凭证；旧库或无权时为空
	 */
	public record LineageView(String requestId, String receiptId, String inBillNo, String originalQuantity, String unit,
			String warehouseQuantity, Boolean restricted, Boolean truncated, String status, List<String> reasons,
			List<LineageStock> stocks, List<LineageMovement> movements, OrganizationTransferView organizationTransfer,
			OrdinaryAllocationView ordinaryAllocation) {

		/** 两类调拨分别核权后附加本仓凭证。 */
		public LineageView withTransfers(OrganizationTransferView organization, OrdinaryAllocationView allocation) {
			return new LineageView(requestId, receiptId, inBillNo, originalQuantity, unit, warehouseQuantity,
					restricted, truncated, status, reasons, stocks, movements, organization, allocation);
		}
	}

	/**
	 * @param records 当前实际目标仓的原号清单
	 * @param total 同一权限范围的精确总数
	 * @param ready 正式交仓账是否部署且保护完整
	 * @param canAccept 当前人员有该仓的受理岗位授权
	 * @param canCancel 当前人员有该仓的原通知关闭权限
	 * @param receivingReady 转换专用实收保护已部署
	 * @param canReceive 当前人员具备本仓原通知接收和入库审核岗位授权
	 * @param reverseReady 转换实收红冲及双边过账保护已部署
	 * @param canRequestReverse 当前人员具备本仓的红冲申请岗位授权
	 * @param canReviewReverse 当前人员具备本仓的异岗红冲复核权限
	 * @param lineageReady 当前环境可读取已实收原件的本仓流向
	 * @param firstSplitPreviewReady 当前仓有实收岗位授权，且首笔分次实收预览目录已就绪
	 * @param splitReceiptReady 实收与逐笔红冲数据库保护完整，本仓可读人员可查看原单分收进度
	 */
	public record Page(List<View> records, long total, boolean ready, boolean canAccept, boolean canCancel,
			boolean receivingReady, boolean canReceive, boolean reverseReady, boolean canRequestReverse,
			boolean canReviewReverse, boolean lineageReady, boolean firstSplitPreviewReady, boolean splitReceiptReady) {
	}
}
