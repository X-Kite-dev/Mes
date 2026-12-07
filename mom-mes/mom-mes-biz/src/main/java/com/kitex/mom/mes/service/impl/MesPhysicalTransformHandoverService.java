package com.kitex.mom.mes.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.dto.MesPhysicalTransformHandoverDTO.History;
import com.kitex.mom.mes.dto.MesPhysicalTransformHandoverDTO.Lookup;
import com.kitex.mom.mes.dto.MesPhysicalTransformHandoverDTO.Prepare;
import com.kitex.mom.mes.dto.MesPhysicalTransformHandoverDTO.PreviousSplitHandover;
import com.kitex.mom.mes.dto.MesPhysicalTransformHandoverDTO.Receipt;
import com.kitex.mom.mes.dto.MesPhysicalTransformHandoverDTO.Release;
import com.kitex.mom.mes.dto.MesPhysicalTransformHandoverDTO.RemainderAvailability;
import com.kitex.mom.mes.dto.MesPhysicalTransformHandoverDTO.RemainderPreview;
import com.kitex.mom.mes.dto.MesPhysicalTransformHandoverDTO.Share;
import com.kitex.mom.mes.dto.MesPhysicalTransformHandoverDTO.SupplyReconciliation;
import com.kitex.mom.mes.dto.MesPhysicalTransformTraceDTO.ReleasedInput;
import com.kitex.mom.mes.mapper.MesPhysicalTransformHandoverMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/** 在同一数据库原单事务中预约或释放转换产出。普通工单的生产与计划回写不参与交仓。 */
@Service
@RequiredArgsConstructor
public class MesPhysicalTransformHandoverService {

	private static final String FINGERPRINT_PATTERN = "[0-9a-f]{64}";
	private static final String QUALITY_RELEASE_ORIGIN = "TRANSFORM_NG_RELEASE";
	private static final String MULTI_ORIGIN_UNPROVEN = "MULTI_ORIGIN_UNPROVEN";
	private static final Set<String> MES_STATES = Set.of("HELD", "RELEASED", "POSTED", "REVERSED");
	private static final Set<String> WMS_STATES = Set.of("AWAITING_WAREHOUSE", "ACCEPTED", "CANCELED", "NOT_ACCEPTED",
			"RECEIVED", "REVERSED");
	private static final Set<String> RELEASED_WMS_STATES = Set.of("CANCELED", "NOT_ACCEPTED");

	private final MesPhysicalTransformHandoverMapper mapper;
	private final MesActualFactoryAccessService access;
	private final MesPhysicalTransformCodec codec;
	private final ObjectMapper json;

	/**
	 * 按实际组织和已认证账户准备原号交仓，余量必须核对已确认的摘要。
	 *
	 * @param command 原请求号、库存 ID、目标仓及余量摘要
	 * @return 同一事务内实际冻结的预约及 WMS 通知
	 */
	@Transactional(rollbackFor = Exception.class)
	public Receipt prepare(Prepare command) {
		String factory = access.require("write");
		require(command != null, "缺少转换产出交仓请求");
		String requestId = requestId(command.requestId());
		long stockId = codec.id(command.stockId());
		String warehouse = codec.code(command.warehouseCode(), "实际收货仓编码", 100);
		requireReady();
		var actor = SecurityUtils.getUser();
		long tenant = TenantContextHolder.getTenantId();
		String expected = command.expectedRemainderFingerprint();
		String raw;
		if (expected == null) {
			raw = mapper.prepare(tenant, factory, requestId, stockId, warehouse, actor.getId(), actor.getUsername());
		} else {
			require(expected.matches(FINGERPRINT_PATTERN), "余量依据已失效，请重新核对可交数量");
			require(remainderReady(), "当前环境未部署放行库存余量交仓");
			raw = mapper.prepareRemainder(tenant, factory, requestId, stockId, warehouse, actor.getId(),
					actor.getUsername(), expected);
		}
		var result = receipt(raw);
		require(requestId.equals(result.requestId()) && command.stockId().equals(result.stockId())
				&& warehouse.equals(result.warehouseCode()) && Objects.equals(expected, result.remainderFingerprint()),
				"原交仓请求与返回的库存、仓库、原号或余量不一致，请原号核对");
		if (expected != null && mapper.splitClosureProjectionInstalled()) {
			// 原写事务继续使用冻结余量；在同一事务从该预约的原号读出前次分收证据。
			var projected = receipt(mapper.readWithSplitClosure(tenant, factory, requestId));
			require(result.requestId().equals(projected.requestId()) && result.holdId().equals(projected.holdId())
					&& result.stockId().equals(projected.stockId()) && result.warehouseCode().equals(projected.warehouseCode())
					&& expected.equals(projected.remainderFingerprint()) && result.quantity().equals(projected.quantity()),
					"交仓原号与已冻结的预约凭证不一致，请原号核对");
			return projected;
		}
		return result;
	}

	/** @return 当前实际组织同一原请求号的永久回执，或明确未找到 */
	@Transactional(readOnly = true)
	public Lookup lookup(String originalRequestId) {
		String factory = access.require("read");
		String requestId = requestId(originalRequestId);
		requireReady();
		long tenant = TenantContextHolder.getTenantId();
		String raw = mapper.splitClosureProjectionInstalled() ? mapper.readWithSplitClosure(tenant, factory, requestId)
				: mapper.read(tenant, factory, requestId);
		if (raw == null) {
			return new Lookup(false, null);
		}
		var result = receipt(raw);
		require(requestId.equals(result.requestId()), "原交仓回执身份不一致");
		return new Lookup(true, result);
	}

	/** @return 与原库存精确关联的交仓历史。缺少升级目录时显式返回不可用 */
	@Transactional(readOnly = true)
	public History history(String originalStockId) {
		String factory = access.require("read");
		long stockId = codec.id(originalStockId);
		if (!ready()) {
			return new History(false, false, false, null, null, null, null, null, null, null, List.of());
		}
		boolean reentryAvailable = mapper.reentryInstalled() && Boolean.TRUE.equals(mapper.reentryReady());
		boolean ngReleaseAvailable = mapper.ngReleaseInstalled() && Boolean.TRUE.equals(mapper.ngReleaseReady());
		Boolean jointOutputAvailable = mapper.jointOutputInstalled() ? Boolean.TRUE.equals(mapper.jointOutputReady()) : null;
		Boolean descendantAvailable = mapper.descendantInstalled() ? Boolean.TRUE.equals(mapper.descendantReady()) : null;
		long tenant = TenantContextHolder.getTenantId();
		String raw = mapper.splitClosureProjectionInstalled() ? mapper.historyWithSplitClosure(tenant, factory, stockId)
				: mapper.history(tenant, factory, stockId);
		require(raw != null, "仓储端未返回交仓历史");
		try {
			List<Receipt> receipts = json.readerForListOf(Receipt.class).readValue(raw);
			require(receipts != null && receipts.size() <= 50, "交仓历史超出原单范围");
			for (Receipt result : receipts) {
				verifyReceipt(result);
				require(originalStockId.equals(result.stockId()), "交仓历史与所选实际库存不一致");
				require(!reentryAvailable || result.handoverRound() != null, "交仓历史尚未核到原轮次");
			}
			var availability = remainderReady() ? readRemainder(tenant, factory, stockId, originalStockId) : null;
			var preview = availability == null ? null : availability.preview();
			var previousSplit = preview == null ? null : preview.previousSplitHandover();
			String remainderStatus = availability == null ? null : availability.code();
			Boolean reconciliationAvailable = MULTI_ORIGIN_UNPROVEN.equals(remainderStatus)
					? mapper.supplyReconciliationInstalled() : null;
			if (mapper.attributedSupplyReconciliationInstalled() && mapper.attributedSupplyAvailable(tenant, factory, stockId)) {
				reconciliationAvailable = true;
			}
			return new History(true, reentryAvailable, ngReleaseAvailable, jointOutputAvailable, descendantAvailable,
					preview, remainderStatus, reconciliationAvailable, previousSplit == null ? null : true, previousSplit, receipts);
		}
		catch (JsonProcessingException failure) {
			throw new CheckedException("交仓历史响应无法完整读取", failure);
		}
	}

	/**
	 * 沿同租户同厂的原放行库存核对供撤及实际生产耗用。读回不修改原供料分配或交仓资格。
	 *
	 * @param originalStockId 原放行子库存 ID
	 * @return 当前库存账及原放行、投料、撤料的原单凭证
	 */
	@Transactional(readOnly = true)
	public SupplyReconciliation supplyReconciliation(String originalStockId) {
		String factory = access.require("read");
		long stockId = codec.id(originalStockId);
		long tenant = TenantContextHolder.getTenantId();
		boolean attributed = mapper.attributedSupplyReconciliationInstalled();
		require(attributed || mapper.supplyReconciliationInstalled(), "当前环境尚未启用放行供撤核对");
		String raw = attributed ? mapper.attributedSupplyReconciliation(tenant, factory, stockId)
				: mapper.supplyReconciliation(tenant, factory, stockId);
		require(raw != null, "当前库存未查到可核的原供撤凭证，请核对所选放行库存");
		try {
			var result = json.readValue(raw, SupplyReconciliation.class);
			require(result != null && originalStockId.equals(result.stockId()), "原供撤凭证与所查库存不一致");
			codec.id(result.qualityReleaseReceiptId());
			codec.id(result.birthFlowId());
			return result;
		}
		catch (JsonProcessingException failure) {
			throw new CheckedException("原供撤凭证响应无法完整读取", failure);
		}
	}

	/**
	 * 原申请人解除未实收预约或原仓已关闭的分收预约。数据库在原交仓锁内复核两侧事实。
	 *
	 * @param originalRequestId 原预约请求号
	 * @param command 释放原因
	 * @return 实际释放及仓库取消回执
	 */
	@Transactional(rollbackFor = Exception.class)
	public Receipt release(String originalRequestId, Release command) {
		String factory = access.require("write");
		String requestId = requestId(originalRequestId);
		require(command != null, "缺少预约释放原因");
		String reason = codec.code(command.reason(), "预约释放原因", 300);
		requireReady();
		var actor = SecurityUtils.getUser();
		long tenant = TenantContextHolder.getTenantId();
		var result = receipt(mapper.release(tenant, factory, requestId, actor.getId(), actor.getUsername(), reason));
		require(requestId.equals(result.requestId()) && "RELEASED".equals(result.status())
				&& RELEASED_WMS_STATES.contains(result.warehouseStatus()), "原预约解除结果未确认，请保留原号核对");
		if ("CANCELED".equals(result.warehouseStatus()) && mapper.splitClosureProjectionInstalled()) {
			// 按原号在本事务读回同一凭证，保持原写函数及其运行时目录保护。
			var closed = receipt(mapper.readWithSplitClosure(tenant, factory, requestId));
			require(result.requestId().equals(closed.requestId()) && result.holdId().equals(closed.holdId())
					&& "RELEASED".equals(closed.status()) && Objects.equals(result.releasedAt(), closed.releasedAt())
					&& reason.equals(closed.releaseReason()) && actor.getId().toString().equals(closed.releasedById()),
					"本次解除的原号、人员或原因不一致，请按原通知核对");
			return closed;
		}
		return result;
	}

	private String requestId(String requestId) {
		return codec.code(requestId, "原交仓请求号", 100);
	}

	private boolean ready() {
		return mapper.installed() && Boolean.TRUE.equals(mapper.ready());
	}

	private boolean remainderReady() {
		return mapper.remainderInstalled() && Boolean.TRUE.equals(mapper.remainderReady());
	}

	/** 预览及历史回执独立核量，原回执永远保留自身过账数量。 */
	private RemainderAvailability readRemainder(long tenant, String factory, long stockId, String originalStockId)
			throws JsonProcessingException {
		String raw = mapper.remainderPreview(tenant, factory, stockId);
		if (raw == null) {
			return null;
		}
		var availability = json.readValue(raw, RemainderAvailability.class);
		var preview = availability.preview();
		require(availability.code() != null && ("READY".equals(availability.code()) == (preview != null)),
				"放行库存的交仓余额状态不完整");
		if (preview != null) {
			require(originalStockId.equals(preview.stockId()) && preview.remainderFingerprint() != null,
					"预览与所选放行库存不一致");
			codec.id(preview.qualityCaseId());
			codec.id(preview.qualityReleaseReceiptId());
			codec.id(preview.birthFlowId());
			codec.code(preview.unit(), "原放行单位", 100);
			if (preview.previousSplitHandover() != null) {
				verifyPreviousSplit(preview.previousSplitHandover());
			}
			BigDecimal quantity = codec.quantity(preview.quantity(), false, "本次可交余量");
			BigDecimal equivalent = readEquivalent(preview.outputSpecKey(), preview.equivalentUnit(), preview.equivalentQuantity());
			verifyRemainder(quantity, equivalent, preview.releasedQuantity(), preview.supplyConsumedQuantity(),
					preview.releasedEquivalentQuantity(), preview.remainderFingerprint());
			var releasedInput = preview.releasedInput();
			if (releasedInput != null) {
				codec.id(preview.executionId());
				codec.id(preview.outputId());
				verifyReleasedInput(releasedInput, preview.shares(), preview.stockId(), preview.executionId(), preview.outputId(),
						preview.qualityCaseId(), preview.qualityReleaseReceiptId());
				require(!preview.birthFlowId().equals(releasedInput.sourceBirthFlowId()),
						"后继库存的放行入库流水与原投入入库流水重复");
			} else {
				require(preview.executionId() == null && preview.outputId() == null, "后继放行余量缺少原投入凭证");
			}
			require(sumShares(preview.shares(), equivalent != null, releasedInput).compareTo(equivalent == null ? quantity : equivalent) == 0,
					"放行库存的余量与原来源分配不一致");
		}
		return availability;
	}

	private void requireReady() {
		require(ready(), "当前环境未部署转换产出交仓，无法确认原单结果");
	}

	/** 严格核对仓库与车间长期回执的原身份和实物数量，缺字段不冒充成功。 */
	private Receipt receipt(String raw) {
		require(raw != null, "原交仓结果未返回，请保留原号核对");
		try {
			var value = json.readValue(raw, Receipt.class);
			verifyReceipt(value);
			return value;
		}
		catch (JsonProcessingException failure) {
			throw new CheckedException("原交仓回执不完整，请保留原号核对", failure);
		}
	}

	private void verifyReceipt(Receipt value) {
		require(value != null, "交仓回执缺失");
		requestId(value.requestId());
		codec.id(value.holdId());
		codec.id(value.stockId());
		codec.id(value.outputId());
		codec.id(value.executionId());
		codec.id(value.preparedById());
		if (value.warehouseNoticeId() != null) {
			codec.id(value.warehouseNoticeId());
		}
		codec.code(value.identifier(), "原件标识", 200);
		codec.code(value.warehouseCode(), "仓库编码", 100);
		codec.code(value.materialCode(), "物料编码", 100);
		codec.code(value.unit(), "产出单位", 100);
		BigDecimal quantity = codec.quantity(value.quantity(), false, "交仓实际量");
		boolean qualityRelease = QUALITY_RELEASE_ORIGIN.equals(value.originType());
		if (qualityRelease) {
			codec.id(value.qualityCaseId());
			codec.id(value.qualityReleaseReceiptId());
		} else {
			require(value.originType() == null && value.qualityCaseId() == null && value.qualityReleaseReceiptId() == null,
					"交仓来源类型与实际放行原件不一致");
		}
		boolean posted = "POSTED".equals(value.status());
		boolean reversed = "REVERSED".equals(value.status());
		require(MES_STATES.contains(Objects.toString(value.status(), ""))
				&& WMS_STATES.contains(Objects.toString(value.warehouseStatus(), ""))
				&& value.preparedAt() != null && !value.preparedAt().isBlank()
				&& (posted == "RECEIVED".equals(value.warehouseStatus()))
				&& (reversed == "REVERSED".equals(value.warehouseStatus()))
				&& (!"ACCEPTED".equals(value.warehouseStatus()) || value.warehouseNoticeId() != null)
				&& (!"RELEASED".equals(value.status())
						|| (value.releasedAt() != null && RELEASED_WMS_STATES.contains(value.warehouseStatus()))),
				"交仓状态或原业务时间不完整");
		if (value.splitClosureStatus() != null) {
			boolean released = "RELEASED".equals(value.splitClosureStatus());
			require((released || "WMS_CLOSED".equals(value.splitClosureStatus())) && qualityRelease
					&& "CANCELED".equals(value.warehouseStatus()) && value.warehouseNoticeId() != null
					&& value.canceledAt() != null && value.cancelReason() != null && value.receiptId() == null,
					"分收关闭未关联正式仓库原单");
			codec.id(value.canceledById());
			require(released ? "RELEASED".equals(value.status()) && value.preparedById().equals(value.releasedById())
					&& value.releasedAt() != null && value.releaseReason() != null
					: "HELD".equals(value.status()) && value.releasedAt() == null,
					"分收关闭和原申请人解除状态不一致");
		}
		if (value.previousSplitHandover() != null) {
			var previous = value.previousSplitHandover();
			var releasedAt = verifyPreviousSplit(previous);
			require(qualityRelease && value.remainderFingerprint() != null
					&& !previous.requestId().equals(value.requestId()) && !previous.holdId().equals(value.holdId())
					&& !previous.warehouseNoticeId().equals(value.warehouseNoticeId())
					&& releasedAt.isBefore(readHandoverTime(value.preparedAt())),
					"前次分收与本次交仓原号、来源或办理顺序不一致");
		}
		if (posted || reversed) {
			verifyPostedReceipt(value);
		}
		if (reversed) {
			verifyReversedReceipt(value);
		}
		verifyRound(value);
		BigDecimal equivalent = readEquivalent(value.outputSpecKey(), value.equivalentUnit(), value.equivalentQuantity());
		var releasedInput = value.releasedInput();
		if (releasedInput != null) {
			verifyReleasedInput(releasedInput, value.shares(), value.stockId(), value.executionId(), value.outputId(),
					value.qualityCaseId(), value.qualityReleaseReceiptId());
		}
		BigDecimal shareQuantity = sumShares(value.shares(), equivalent != null, releasedInput);
		if (equivalent != null || qualityRelease || releasedInput != null) {
			require(shareQuantity.compareTo(equivalent == null ? quantity : equivalent) == 0,
					"交仓来源分配量与本次交仓份额不一致");
		}
		if (value.releasedQuantity() != null || value.supplyConsumedQuantity() != null
				|| value.releasedEquivalentQuantity() != null || value.remainderFingerprint() != null) {
			require(qualityRelease, "余量交仓缺少原质量放行来源");
			verifyRemainder(quantity, equivalent, value.releasedQuantity(), value.supplyConsumedQuantity(),
					value.releasedEquivalentQuantity(), value.remainderFingerprint());
		}
	}

	/** 核对前次分收原号、仓库通知与两岗办理时间，返回前次实际解占时间。 */
	private OffsetDateTime verifyPreviousSplit(PreviousSplitHandover previous) {
		requestId(previous.requestId());
		codec.id(previous.holdId());
		codec.id(previous.warehouseNoticeId());
		codec.code(previous.warehouseCode(), "前次收货仓编码", 100);
		var canceledAt = readHandoverTime(previous.canceledAt());
		var releasedAt = readHandoverTime(previous.releasedAt());
		require(previous.receiptCount() > 0 && !releasedAt.isBefore(canceledAt), "前次分收的笔数或关单、解占顺序不一致");
		return releasedAt;
	}

	private OffsetDateTime readHandoverTime(String value) {
		require(value != null && !value.isBlank(), "交仓凭证缺少实际办理时间");
		try {
			return OffsetDateTime.parse(value);
		}
		catch (DateTimeParseException failure) {
			throw new CheckedException("交仓凭证的实际办理时间无法读取", failure);
		}
	}

	private BigDecimal readEquivalent(String specification, String unit, String quantity) {
		if (specification == null && unit == null && quantity == null) {
			return null;
		}
		codec.code(specification, "联产产出规格", 100);
		codec.code(unit, "联产共同当量单位", 100);
		return codec.derivedEquivalent(quantity, "本次交仓共同当量");
	}

	/** 核对放行原量、净供出及交仓量，按同一线性系数复核联产共同当量。 */
	private void verifyRemainder(BigDecimal quantity, BigDecimal equivalent, String releasedValue, String suppliedValue,
			String releasedEquivalentValue, String fingerprint) {
		require(fingerprint != null && fingerprint.matches(FINGERPRINT_PATTERN), "放行余量依据摘要缺失");
		BigDecimal released = codec.quantity(releasedValue, false, "原放行实物量");
		BigDecimal supplied = codec.quantity(suppliedValue, true, "已净供出量");
		require(quantity.add(supplied).compareTo(released) == 0, "原放行量与净供出及本次交仓量不一致");
		if (equivalent == null) {
			require(releasedEquivalentValue == null, "普通放行余量的当量字段不一致");
		} else {
			BigDecimal originalEquivalent = codec.derivedEquivalent(releasedEquivalentValue, "原放行共同当量");
			require(equivalent.multiply(released).compareTo(originalEquivalent.multiply(quantity)) == 0,
					"放行余量与原共同当量换算不一致");
		}
	}

	/** 按原分配边求和，联产使用来源的全部当量精度。 */
	private BigDecimal sumShares(List<Share> shares, boolean joint, ReleasedInput releasedInput) {
		require(shares != null && !shares.isEmpty() && shares.size() <= 50, "交仓原来源份额缺失");
		var allocations = new HashSet<String>();
		BigDecimal total = BigDecimal.ZERO;
		for (var share : shares) {
			require(share != null && allocations.add(share.allocationId()), "交仓来源份额缺失或重复");
			codec.id(share.allocationId());
			codec.id(share.inputId());
			codec.id(share.sourceStockId());
			codec.id(share.outFlowId());
			codec.code(share.sourceUnit(), "来源单位", 100);
			BigDecimal inputQuantity = codec.quantity(share.inputQuantity(), false, "原投入量");
			if (releasedInput == null) {
				codec.id(share.sourceReportId());
				require(share.qualityOriginCaseId() == null && share.qualityReleaseReceiptId() == null
						&& share.sourceBirthFlowId() == null, "报工投入存在不一致的质量放行来源");
			} else {
				require(share.sourceReportId() == null && !share.sourceStockId().equals(releasedInput.sourceOutputStockId())
						&& (releasedInput.sourceStockId() == null || share.sourceStockId().equals(releasedInput.sourceStockId()))
						&& !share.outFlowId().equals(releasedInput.sourceBirthFlowId())
						&& share.sourceUnit().equals(releasedInput.unit())
						&& inputQuantity.compareTo(new BigDecimal(releasedInput.quantity())) == 0
						&& releasedInput.qualityOriginCaseId().equals(share.qualityOriginCaseId())
						&& releasedInput.qualityReleaseReceiptId().equals(share.qualityReleaseReceiptId())
						&& releasedInput.sourceBirthFlowId().equals(share.sourceBirthFlowId()),
						"再次转换直接投入与原放行、出生流水或实物量不一致");
			}
			BigDecimal allocated = joint ? codec.derivedEquivalent(share.equivalentQuantity(), "联产来源份额")
					: codec.quantity(share.equivalentQuantity(), false, "本产出分配量");
			total = total.add(allocated);
		}
		return total;
	}

	/** 分别核直接投入和上游原放行全份分配，避免把同一上游份额重复记入多个后继实收。 */
	private void verifyReleasedInput(ReleasedInput input, List<Share> directShares, String stockId, String executionId,
			String outputId, String qualityCaseId, String qualityReleaseReceiptId) {
		codec.verifyReleasedAncestry(input);
		require(directShares != null && directShares.size() == 1 && directShares.get(0) != null
				&& !stockId.equals(directShares.get(0).sourceStockId()), "再次转换交仓缺少唯一实际投入");
		for (ReleasedInput level = input; level != null; level = level.parent()) {
			require(!level.sourceExecutionId().equals(executionId) && !level.sourceOutputId().equals(outputId)
					&& !level.sourceOutputStockId().equals(stockId) && !stockId.equals(level.sourceStockId())
					&& !level.qualityOriginCaseId().equals(qualityCaseId)
					&& !level.qualityReleaseReceiptId().equals(qualityReleaseReceiptId),
					"本次出入库与上游放行身份重复");
		}
	}

	private void verifyPostedReceipt(Receipt value) {
		codec.id(value.warehouseNoticeId());
		codec.id(value.receiptId());
		codec.id(value.inBillId());
		codec.id(value.wmsStockId());
		codec.id(value.wmsInFlowId());
		codec.id(value.mesOutFlowId());
		codec.id(value.receivedById());
		codec.code(value.siteCode(), "实际收货库位编码", 100);
		require(value.receivedAt() != null && !value.receivedAt().isBlank(), "交仓实收时间缺失");
	}

	/** 冲销有独立的两侧流水和原号，同时保留已核验的原实收凭证。 */
	private void verifyReversedReceipt(Receipt value) {
		require("POSTED".equals(value.reversalState()), "交仓冲销尚无正式过账状态");
		codec.id(value.reversalId());
		codec.id(value.reversalApplicantId());
		codec.id(value.wmsOutFlowId());
		codec.id(value.mesReturnFlowId());
		codec.id(value.reversedById());
		codec.code(value.reversalRequestId(), "交仓冲销原号", 100);
		codec.code(value.reversalBillNo(), "仓库冲销单号", 100);
		require(value.reversedAt() != null && !value.reversedAt().isBlank(), "交仓冲销入账时间缺失");
	}

	/** 旧库和首轮没有前置凭证，后续轮次必须指向另一笔已实收、已冲销原件。 */
	private void verifyRound(Receipt value) {
		int round = value.handoverRound() == null ? 1 : value.handoverRound();
		require(round > 0, "交仓轮次无效");
		if (round == 1) {
			require(value.previousHandoverRequestId() == null && value.previousReceiptId() == null
					&& value.previousReversalId() == null && value.previousReversalBillNo() == null,
					"首轮交仓不应含前置冲销凭证");
			return;
		}
		codec.id(value.previousReceiptId());
		codec.id(value.previousReversalId());
		codec.code(value.previousHandoverRequestId(), "前次交仓原号", 100);
		codec.code(value.previousReversalBillNo(), "前次仓库冲销单号", 100);
		require(!value.previousHandoverRequestId().equals(value.requestId())
				&& !value.previousReceiptId().equals(value.receiptId()) && !value.previousReversalId().equals(value.reversalId()),
				"前次交仓、实收及冲销凭证不能和本轮共用");
	}
}
