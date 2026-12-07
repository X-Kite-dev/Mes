package com.kitex.mom.wms.service.inNotice;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.component.PermissionService;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.wms.dto.WmsOrganizationTransferDTO.OrganizationTransferView;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.AllocationEffect;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.FirstSplitPreview;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.LineageMovement;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.LineageView;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.OrdinaryAllocationView;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.Page;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.ReceiptPosting;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.Records;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.ReversalApplication;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.ReversalDecision;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.ReleasedInput;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.ReversalView;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.SplitClosure;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.SplitLineage;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.SplitPage;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.SplitPosting;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.SplitReceipt;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.SplitReversalApplication;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.SplitReversalView;
import com.kitex.mom.wms.dto.WmsPhysicalTransformHandoverDTO.View;
import com.kitex.mom.wms.entity.WmsInBillDetailEntity;
import com.kitex.mom.wms.mapper.WmsPhysicalTransformHandoverMapper;
import com.kitex.mom.wms.service.WmsAllocationStockEvidenceService;
import com.kitex.mom.wms.service.WmsAllocationStockEvidenceService.ReadableSides;
import com.kitex.mom.wms.service.WmsIdentifierPolicyService;
import com.kitex.mom.wms.service.WmsMobileWarehouseAccess;
import com.kitex.mom.wms.service.WmsWarehouseBusinessGuard;
import com.kitex.mom.wms.service.WmsWarehousePlacementGuard;
import com.kitex.mom.wms.service.bill.WmsBillPermissionProofs;
import com.kitex.mom.wms.service.bill.WmsBillPermissionProofs.Check;
import com.kitex.mom.wms.service.organization.WmsOrganizationTransferAccess;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.StringJoiner;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/** 按仓核验 MES 转换产出的交仓、实收及红冲权限，并读取原号凭证。 */
@Service
@RequiredArgsConstructor
public class WmsPhysicalTransformHandoverService {

	private static final String NOTICE_FAMILY = "in_notice_product";
	private static final String BILL_FAMILY = "in_bill_product";
	private static final int MAX_PAGE_SIZE = 50;
	private static final int MAX_SPLIT_REVERSE_STOCK_ROWS = 200;
	private static final int MAX_REASON_LENGTH = 300;
	private static final int MAX_REVERSAL_STOCK_ROWS = 200;
	private static final int MAX_STOCK_DECIMAL_LENGTH = 350;
	private static final String REQUEST_ID_PATTERN = "[A-Za-z0-9_-]{16,100}";
	private static final int MAX_RELEASE_LEVELS = 32;
	private static final String QUANTITY_PATTERN = "(0|[1-9][0-9]{0,19})(\\.[0-9]{1,8})?";
	private static final String DERIVED_EQUIVALENT_PATTERN = "(0|[1-9][0-9]{0,27})(\\.[0-9]{1,16})?";
	private static final Set<String> LINEAGE_STATUS = Set.of("DIRECT_REVIEW", "MOVED_REVIEW", "OUTBOUND_REVIEW",
			"QUALITY_REVIEW", "EVIDENCE_GAP", "REVERSED");

	private final WmsPhysicalTransformHandoverMapper mapper;
	private final WmsMobileWarehouseAccess access;
	private final WmsWarehouseBusinessGuard warehouses;
	private final WmsWarehousePlacementGuard placements;
	private final WmsIdentifierPolicyService identifiers;
	private final PermissionService permissions;
	private final WmsBillPermissionProofs proofs;
	private final WmsOrganizationTransferAccess organizationTransfers;
	private final WmsAllocationStockEvidenceService ordinaryAllocations;
	private final ObjectMapper json;
	private final PlatformTransactionManager transactions;

	/** 已授权仓的分页和岗位动作。未部署时返回明确的能力状态。 */
	@Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
	public Page page(String warehouse, int page, int size) {
		var scope = scope(warehouse, false);
		var grants = grants(warehouse);
		require(grants.readable(), "当前仓库没有转换交仓查看权限");
		require(page >= 1 && size >= 1 && size <= MAX_PAGE_SIZE, "每页允许查看 1 至 50 条交仓申请");
		if (!ready()) {
			return new Page(List.of(), 0, false, false, false, false, false, false, false, false, false, false, false);
		}
		var result = decode(mapper.page(scope.tenant(), scope.factory(), warehouse, page, size), Records.class);
		require(result != null && result.records() != null && result.records().size() <= size
				&& result.total() >= result.records().size(), "转换交仓分页凭证不完整");
		for (var record : result.records()) {
			checkRecord(record, warehouse, null);
		}
		boolean receivingReady = receivingReady();
		boolean canReceive = receivingReady && grants.canReceive();
		boolean reverseReady = receivingReady && reversalReady();
		return new Page(result.records(), result.total(), true, grants.accept(), grants.cancel(), receivingReady,
				canReceive, reverseReady, reverseReady && grants.applyReverse(),
				reverseReady && grants.review(), lineageReady(), canReceive && firstSplitPreviewReady(), splitReceiptReady());
	}

	/** 核同一组织、目标仓、永久原号。原号缺失时返回空。 */
	@Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
	public View read(String warehouse, String request) {
		var scope = scope(warehouse, false);
		require(grants(warehouse).readable(), "当前仓库没有转换交仓查看权限");
		checkRequest(request);
		assertReady();
		return readOriginal(scope, warehouse, request);
	}

	/**
	 * 沿本仓已经受理的交仓原件读取首笔拟收份额，在同一只读快照核对原冻结来源。
	 * @param warehouse 原实际接收仓
	 * @param request MES 交仓原号
	 * @param quantity 按原库存单位输入、严格小于预约量的正十进制文本
	 * @return 当前快照的拟收实物量及有据份额
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public FirstSplitPreview previewFirstSplit(String warehouse, String request, String quantity) {
		var scope = scope(warehouse, false);
		require(grants(warehouse).canReceive(), "当前仓库缺少转换交仓接收或入库审核权限");
		checkRequest(request);
		BigDecimal requested = remainderQuantity(quantity, false);
		assertReady();
		require(firstSplitPreviewReady(),
				"当前环境尚未启用转换交仓分次实收预览");
		var original = readOriginal(scope, warehouse, request);
		require(original != null && "HELD".equals(original.status()) && "ACCEPTED".equals(original.warehouseStatus())
				&& idText(original.warehouseNoticeId()) && original.receiptId() == null,
				"当前原号未处于已受理且尚未实收状态");
		BigDecimal reserved = remainderQuantity(original.quantity(), false);
		require(requested.compareTo(reserved) < 0, "首笔拟收量须小于原预约量");
		var policy = identifiers.resolveEffective("product", original.materialCode());
		require(!"SN".equals(original.objectType()) && (policy == null || !Boolean.TRUE.equals(policy.getSerialManaged())),
				"单件管理实物须按原件整笔实收");
		var preview = decode(mapper.previewFirstSplit(scope.tenant(), scope.factory(), request, warehouse, requested),
				FirstSplitPreview.class);
		require(preview != null, "当前原号的首笔分次实收来源尚不能核定，请核对原交仓记录");
		checkFirstSplitPreview(preview, original, requested, reserved);
		return preview;
	}

	/** 在同一只读快照回读同仓的原预约、净收、待收和各笔永久凭证。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public SplitPage readSplit(String warehouse, String handover, int page, int size) {
		var scope = scope(warehouse, false);
		var grants = grants(warehouse);
		require(grants.readable(), "当前仓库没有转换交仓查看权限");
		checkRequest(handover);
		require(page >= 1 && size >= 1 && size <= MAX_PAGE_SIZE, "每页允许查看 1 至 50 笔分次实收");
		assertSplitReceiptReady();
		var result = decode(mapper.readSplit(scope.tenant(), scope.factory(), handover, warehouse, page, size), SplitPage.class);
		if (result == null) {
			return null;
		}
		var original = splitOriginal(scope, warehouse, handover);
		checkSplitPage(result, original, page, size);
		String state = Objects.toString(result.state(), "OPEN");
		boolean open = "OPEN".equals(state);
		boolean acceptsReceipts = open && remainderQuantity(result.remainingQuantity(), true).signum() > 0;
		require(result.state() == null || result.acceptsReceipts() == acceptsReceipts, "分收当前可收量与原通知状态不一致");
		SplitClosure closure = null;
		if (result.total() > 0 && splitClosureReady()) {
			closure = decode(mapper.readSplitClosure(scope.tenant(), scope.factory(), warehouse, handover), SplitClosure.class);
			checkSplitClosure(closure, result, original, state);
		}
		return new SplitPage(result.requestId(), result.holdId(), result.stockId(), result.warehouseCode(),
				result.identifier(), result.materialCode(), result.unit(), result.originFingerprint(), result.reservedQuantity(),
				result.remainingQuantity(), result.netReceivedQuantity(), result.records(), result.total(),
				open && grants.canReceive(), open && grants.applyReverse(), open && grants.review(), scope.actor().toString(),
				splitLineageReady(), state, acceptsReceipts, closure,
				open && grants.cancel() && closure != null && "READY_TO_CLOSE".equals(closure.state()));
	}

	/** 原号用于断线恢复。不存在时返回空，已红冲的原收货仍可查。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public SplitReceipt readSplitReceipt(String warehouse, String handover, String request) {
		var scope = scope(warehouse, false);
		require(grants(warehouse).readable(), "当前仓库没有转换交仓查看权限");
		checkSplitReceiptKey(handover, request);
		assertSplitReceiptReady();
		var receipt = findSplitReceipt(scope, warehouse, handover, request);
		if (receipt != null) {
			checkSplitReceipt(receipt, splitOriginal(scope, warehouse, handover), request);
		}
		return receipt;
	}

	/** 只在原收货仓权限内展示本笔实收的原库存、仓内实际移动和红冲。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public SplitLineage readSplitLineage(String warehouse, String handover, String request) {
		var scope = scope(warehouse, false);
		require(grants(warehouse).readable(), "当前仓库没有转换交仓查看权限");
		checkSplitReceiptKey(handover, request);
		require(splitLineageReady(), "当前环境尚未完整部署逐笔分收库存去向核对");
		var receipt = findSplitReceipt(scope, warehouse, handover, request);
		if (receipt == null) {
			return null;
		}
		checkSplitReceipt(receipt, splitOriginal(scope, warehouse, handover), request);
		var lineage = decode(mapper.readSplitLineage(scope.tenant(), scope.factory(), warehouse, handover, request), SplitLineage.class);
		checkSplitLineage(lineage, receipt);
		return lineage;
	}

	/** 先核同号原回证。新实收按本仓、实际落位、实扫和精确扣前量在同一事务记账。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public SplitReceipt receiveSplit(String handover, SplitPosting posting) {
		require(posting != null, "请确认本笔实收原号、实收数量及实际落位");
		String warehouse = posting.warehouseCode();
		var scope = scope(warehouse, true);
		require(grants(warehouse).canReceive(), "当前仓库缺少转换交仓接收或入库审核权限");
		String request = posting.receiptRequestId();
		checkSplitReceiptKey(handover, request);
		String site = requiredCode(posting.siteCode(), 100, "请选择实际接收库位");
		String scanned = requiredCode(posting.identifier(), 255, "请扫描实际转换产出标识");
		String container = optionalContainer(posting.containerCode());
		BigDecimal quantity = splitPostingQuantity(posting.quantity());
		BigDecimal before = splitPostingQuantity(posting.expectedBefore());
		String fingerprint = posting.originFingerprint();
		require(splitFingerprint(fingerprint) && quantity.compareTo(before) <= 0, "本笔实收量、预计扣前量或原来源摘要不完整");
		assertSplitReceiptReady();

		var original = splitOriginal(scope, warehouse, handover);
		require(scanned.equals(original.identifier()) && before.compareTo(remainderQuantity(original.quantity(), false)) <= 0,
				"实扫标识或预计扣前量与原交仓不一致");
		var result = findSplitReceipt(scope, warehouse, handover, request);
		if (result == null) {
			require("HELD".equals(original.status()) && "ACCEPTED".equals(original.warehouseStatus())
					&& idText(original.warehouseNoticeId()) && original.receiptId() == null && !"SN".equals(original.objectType()),
					"该原号未处于可办理分收的已受理状态，或属于整件收货");
			warehouses.check(warehouse, "product", true);
			placements.check(warehouse, List.of(new WmsWarehousePlacementGuard.Placement(site, container)));
			require(mapper.lockReceiptPolicy(), "仓库标识规则正在维护，请按交仓原号再试");
			require(!precheckIdentifiers(original, quantity), "单件管理物料须按原件整笔实收");
			result = decode(mapper.receiveSplit(scope.tenant(), scope.factory(), handover, warehouse, request, site,
					container, scanned, quantity, before, fingerprint, scope.actor(), scope.account(), IdWorker.getId()),
					SplitReceipt.class);
		}
		checkSplitReceipt(result, original, request);
		require(site.equals(result.siteCode()) && Objects.equals(container, result.containerCode())
				&& scope.actor().toString().equals(result.receivedById()) && fingerprint.equals(result.originFingerprint())
				&& quantity.compareTo(remainderQuantity(result.quantity(), false)) == 0
				&& before.compareTo(remainderQuantity(result.beforeQuantity(), false)) == 0,
				"同号实收的位置、数量、来源或办理人不一致，请核对原回证");
		return result;
	}

	/** 同仓申请红冲选中的实际分收凭证。重复原号核对原申请人、原因和实收。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public SplitReversalView requestSplitReversal(String handover, String receiptRequest, SplitReversalApplication application) {
		require(application != null, "请填写分次实收的红冲申请");
		String warehouse = application.warehouseCode();
		var scope = scope(warehouse, true);
		require(grants(warehouse).applyReverse(), "当前仓库没有转换实收红冲申请权限");
		String request = application.reversalRequestId();
		checkSplitReversalKeys(handover, receiptRequest, request);
		String reason = reversalReason(application.reason(), "申请");
		assertSplitReceiptReady();
		var original = splitOriginal(scope, warehouse, handover);
		var receipt = findSplitReceipt(scope, warehouse, handover, receiptRequest);
		checkSplitReceipt(receipt, original, receiptRequest);
		var result = decode(mapper.requestSplitReversal(scope.tenant(), scope.factory(), warehouse, handover, receiptRequest,
				request, reason, scope.actor(), scope.account(), IdWorker.getId()), SplitReversalView.class);
		checkSplitReversal(result, receipt, request, original);
		require(scope.actor().toString().equals(result.applicantId()) && reason.equals(result.reason()),
				"该红冲原号绑定的申请人或原因与本次不一致，请核对原回证");
		return result;
	}

	/** 从永久红冲原号回读原申请和办理事实，包括后来被新申请替换显示的旧凭证。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public SplitReversalView readSplitReversal(String warehouse, String handover, String request) {
		var scope = scope(warehouse, false);
		require(grants(warehouse).readable(), "当前仓库没有转换交仓查看权限");
		checkReversalKeys(handover, request);
		assertSplitReceiptReady();
		var result = decode(mapper.readSplitReversal(scope.tenant(), scope.factory(), warehouse, handover, request), SplitReversalView.class);
		if (result != null) {
			checkLinkedSplitReversal(scope, warehouse, handover, request, result);
		}
		return result;
	}

	/** 申请人可撤回，审批人须与申请人不同。办理结果沿原申请和原实收回证核对。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public SplitReversalView decideSplitReversal(String handover, String request, ReversalDecision decision) {
		require(decision != null && decision.action() != null, "请选择红冲处理动作");
		String action = decision.action();
		String status = switch (action) {
			case "POST" -> "POSTED";
			case "REJECT" -> "REJECTED";
			case "WITHDRAW" -> "WITHDRAWN";
			default -> throw new CheckedException("请选择有效的红冲处理动作");
		};
		String warehouse = decision.warehouseCode();
		var scope = scope(warehouse, true);
		var grants = grants(warehouse);
		require("WITHDRAW".equals(action) ? grants.applyReverse() : grants.review(), "当前仓库没有该红冲办理权限");
		checkReversalKeys(handover, request);
		String reason = reversalReason(decision.reason(), "处理");
		assertSplitReceiptReady();
		var application = decode(mapper.readSplitReversal(scope.tenant(), scope.factory(), warehouse, handover, request),
				SplitReversalView.class);
		checkLinkedSplitReversal(scope, warehouse, handover, request, application);
		String document;
		if (application.warehouseStockRows() != null) {
			// 永久原申请决定份数。首份沿真实红冲编号，只有首次实际批准才申请其余标准明细编号。
			String identifiers = "POST".equals(action) && "PENDING".equals(application.status())
					? IntStream.range(1, application.warehouseStockRows().size()).mapToObj(index -> Long.toString(IdWorker.getId()))
							.collect(Collectors.joining(","))
					: "";
			document = mapper.decideMultiSplitReversal(scope.tenant(), scope.factory(), warehouse, handover, request,
					action, reason, scope.actor(), scope.account(), identifiers);
		} else {
			document = mapper.decideSplitReversal(scope.tenant(), scope.factory(), warehouse, handover, request,
					action, reason, scope.actor(), scope.account());
		}
		var result = decode(document, SplitReversalView.class);
		checkLinkedSplitReversal(scope, warehouse, handover, request, result);
		require(status.equals(result.status()) && scope.actor().toString().equals(result.reviewedById())
				&& reason.equals(result.reviewReason()), "该红冲原号办理结果与本次不一致，请核对原回证");
		return result;
	}

	/** 预览须引用同一预约，逐边数量允许减少，原来源身份及顺序保持冻结值。 */
	private void checkFirstSplitPreview(FirstSplitPreview preview, View original, BigDecimal requested, BigDecimal reserved) {
		require(original.requestId().equals(preview.requestId()) && original.warehouseCode().equals(preview.warehouseCode())
				&& idText(preview.holdId()) && idText(preview.stockId())
				&& Objects.equals(original.holdId(), preview.holdId()) && Objects.equals(original.stockId(), preview.stockId())
				&& Objects.equals(original.identifier(), preview.identifier()) && Objects.equals(original.materialCode(), preview.materialCode())
				&& Objects.equals(original.unit(), preview.unit()) && preview.originFingerprint() != null
				&& preview.originFingerprint().matches("[0-9a-f]{64}")
				&& remainderQuantity(preview.reservedQuantity(), false).compareTo(reserved) == 0
				&& remainderQuantity(preview.quantity(), false).compareTo(requested) == 0,
				"分次实收预览与原预约实物或数量不一致");
		String shareUnit = original.equivalentUnit() == null ? original.unit() : original.equivalentUnit();
		BigDecimal reservedEquivalent = original.equivalentQuantity() == null ? reserved
				: positiveJointQuantity(original.equivalentQuantity());
		BigDecimal equivalent = positiveJointQuantity(preview.equivalentQuantity());
		require(Objects.equals(shareUnit, preview.equivalentUnit())
				&& equivalent.multiply(reserved).compareTo(reservedEquivalent.multiply(requested)) == 0,
				"分次实收预览的共同当量与原预约不一致");
		checkFrozenShareSubset(original.shares(), preview.shares(), equivalent);
	}

	/** 试算和正式分收均要求原序、完整来源身份和精确共同当量，不接受仅合计相同的另一来源。 */
	private void checkFrozenShareSubset(List<JsonNode> original, List<JsonNode> shares, BigDecimal equivalent) {
		require(shares != null && !shares.isEmpty() && shares.size() <= original.size(), "分次实收缺少实际来源份额");
		int matched = 0;
		BigDecimal total = BigDecimal.ZERO;
		for (JsonNode frozen : original) {
			if (matched == shares.size()) {
				break;
			}
			var share = shares.get(matched);
			require(share != null && share.isObject() && idText(share.path("allocationId").textValue()),
					"分次实收来源份额的身份无效");
			if (!frozen.path("allocationId").equals(share.path("allocationId"))) {
				continue;
			}
			ObjectNode originalSource = frozen.deepCopy();
			ObjectNode previewSource = share.deepCopy();
			BigDecimal available = positiveJointQuantity(originalSource.path("equivalentQuantity").textValue());
			BigDecimal amount = positiveJointQuantity(previewSource.path("equivalentQuantity").textValue());
			originalSource.remove("equivalentQuantity");
			previewSource.remove("equivalentQuantity");
			require(originalSource.equals(previewSource) && amount.compareTo(available) <= 0,
					"分次实收的原来源身份或份额不一致");
			total = total.add(amount);
			matched++;
		}
		require(matched == shares.size() && total.compareTo(equivalent) == 0,
				"分次实收来源顺序或共同当量合计与原预约不一致");
	}

	/**
	 * 在同一只读快照核对实际本仓实收和流转。仓库只能查其授权原仓，查询不会跨仓展开其他库存明细。
	 *
	 * @param warehouse 已选定并通过既有成品单据仓级来源证明的接收仓
	 * @param request 要核对的交仓原号，必须已有实收入库凭证
	 * @return 实收凭证和本仓可核流向；部署缺失或同号实际凭证不符时明确拒绝
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public LineageView readLineage(String warehouse, String request) {
		var scope = scope(warehouse, false);
		require(grants(warehouse).readable(), "当前仓库没有转换交仓查看权限");
		checkRequest(request);
		require(lineageReady(), "当前环境尚未部署转换实收流向或必要目录不可用");
		var original = readOriginal(scope, warehouse, request);
		require(original != null && idText(original.receiptId())
				&& ("RECEIVED".equals(original.warehouseStatus()) || "REVERSED".equals(original.warehouseStatus())),
				"当前仓库未核到该原号的实际入库凭证");
		var raw = mapper.returnedReversalInstalled()
				? mapper.readReturnedLineage(scope.tenant(), scope.factory(), warehouse, request)
				: mapper.readLineage(scope.tenant(), scope.factory(), warehouse, request);
		var lineage = decode(raw, LineageView.class);
		checkLineage(lineage, original);
		return lineage.withTransfers(readOrganizationTransfer(scope, warehouse, request),
				readOrdinaryAllocation(scope, warehouse, request));
	}

	/** 普通调拨沿当前仓分侧授权，还须在 SQL 中先按所属侧过滤再生成聚合和分页诊断。 */
	private OrdinaryAllocationView readOrdinaryAllocation(Scope scope, String warehouse, String request) {
		var sides = ordinaryAllocations.readableSides(warehouse);
		if ((!sides.source() && !sides.target()) || !mapper.ordinaryAllocationInstalled()) {
			return null;
		}
		String raw = mapper.readOrdinaryAllocation(scope.tenant(), scope.factory(), warehouse, request,
				sides.source(), sides.target());
		var view = decode(raw, OrdinaryAllocationView.class);
		if (view != null) {
			require(view.truncated() != null && view.evidenceGap() != null && view.transfers() != null
					&& view.transfers().stream().allMatch(effect -> isAuthorizedAllocationEffect(effect, sides)),
					"本仓普通调拨凭证不完整，请重新查原号");
		}
		return view;
	}

	private boolean isAuthorizedAllocationEffect(AllocationEffect effect, ReadableSides sides) {
		if (effect == null || effect.kind() == null || !idText(effect.billId()) || !idText(effect.flowId())
				|| effect.billNo() == null || effect.billNo().isBlank()
				|| (effect.sourceFlowId() != null && !idText(effect.sourceFlowId()))
				|| (effect.stockId() != null && !idText(effect.stockId()))) {
			return false;
		}
		return switch (effect.kind()) {
			case "ISSUE", "CANCEL_RETURN", "OVER_ISSUE_ADJUST", "OVER_RETURN" -> sides.source();
			case "RECEIVE", "OVER_ACCEPT" -> sides.target();
			default -> false;
		};
	}

	/** 已核实收的同一组织、仓和原号还需具备组织调拨查看权限，接收侧明细不从原仓查询。 */
	private OrganizationTransferView readOrganizationTransfer(Scope scope, String warehouse, String request) {
		var organizationScope = new WmsOrganizationTransferAccess.Scope(scope.tenant(), scope.factory(), warehouse,
				scope.account(), scope.actor());
		if (warehouse.contains("*") || warehouse.contains("?") || !organizationTransfers.allowed(organizationScope, "view")
				|| !mapper.organizationTransferInstalled()) {
			return null;
		}
		var raw = mapper.readOrganizationTransfer(scope.tenant(), scope.factory(), warehouse, request);
		var view = decode(raw, OrganizationTransferView.class);
		if (view != null) {
			require(view.truncated() != null && view.evidenceGap() != null && view.transfers() != null
					&& view.transfers().stream().allMatch(effect -> effect != null && ("SHIP".equals(effect.kind())
							|| "RETURN".equals(effect.kind()))), "本仓调拨凭证不完整，请重新查原号");
		}
		return view;
	}

	/** 当前目标仓仅受理实际仍占用的原产出；函数决定同号回放和并发先后。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public View accept(String warehouse, String request) {
		var scope = scope(warehouse, true);
		require(grants(warehouse).accept(), "当前仓库没有转换交仓受理权限");
		checkRequest(request);
		assertReady();
		warehouses.check(warehouse, "product", true);
		var receipt = decode(mapper.accept(scope.tenant(), scope.factory(), request, warehouse, scope.actor(), scope.account()), View.class);
		checkRecord(receipt, warehouse, request);
		require("ACCEPTED".equals(receipt.warehouseStatus()), "该原号未能受理，请核对当前交仓状态");
		return receipt;
	}

	/** 原仓作废未收通知，或关闭已全部红回的分收原单。永久回执核同一通知、办理人和原因。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public View cancel(String warehouse, String request, String reason) {
		var scope = scope(warehouse, true);
		require(grants(warehouse).cancel(), "当前仓库没有转换交仓作废权限");
		checkRequest(request);
		String trimmed = reason == null ? "" : reason.strip();
		require(!trimmed.isEmpty() && trimmed.length() <= MAX_REASON_LENGTH,
				"请填写 1 至 300 字的原通知关闭原因");
		assertReady();
		var receipt = decode(mapper.cancel(scope.tenant(), scope.factory(), request, warehouse, scope.actor(), scope.account(), trimmed), View.class);
		checkRecord(receipt, warehouse, request);
		require("CANCELED".equals(receipt.warehouseStatus()) && trimmed.equals(receipt.cancelReason())
				&& scope.actor().toString().equals(receipt.canceledById()) && receipt.canceledAt() != null,
				"原通知关闭的实际人员、原因或回执不一致，请按原号核对");
		return receipt;
	}

	/** 拣选库位和实扫标识在写入前预核，专用数据库事务锁内核实实际库存和永久回证。 */
	@Transactional(propagation = Propagation.NOT_SUPPORTED)
	public View receive(String request, ReceiptPosting posting) {
		require(posting != null, "请选择实际接收库位并扫描转换产出");
		String warehouse = posting.warehouseCode();
		var scope = scope(warehouse, true);
		require(grants(warehouse).canReceive(), "当前仓库缺少转换交仓接收或入库审核权限");
		checkRequest(request);
		assertReady();
		require(receivingReady(), "当前环境尚未部署转换交仓实收或必要保护未启用");
		String site = requiredCode(posting.siteCode(), 100, "请选择实际接收库位");
		String scanned = requiredCode(posting.identifier(), 100, "请扫描实际转换产出标识");
		String container = optionalContainer(posting.containerCode());
		var original = decode(mapper.read(scope.tenant(), scope.factory(), request, warehouse), View.class);
		checkRecord(original, warehouse, request);
		require(!"REVERSED".equals(original.warehouseStatus()), "原实收已红冲，请查回执");
		require(scanned.equals(original.identifier()), "实际扫描的标识与原转换产出不一致");
		if ("RECEIVED".equals(original.warehouseStatus())) {
			// 持久回证已确认的同号操作按原地点回读，不套用今天的库位/物料策略，也不重复写库存。
			checkPosted(original, site, container);
			return original;
		}
		require("HELD".equals(original.status()) && "ACCEPTED".equals(original.warehouseStatus()),
				"请先按原号完成转换交仓受理，再办理实收");
		warehouses.check(warehouse, "product", true);
		placements.check(warehouse, List.of(new WmsWarehousePlacementGuard.Placement(site, container)));
		return post(scope, original, site, scanned, container);
	}

	/** 支持从仓库清单及原红冲号独立核对结果。 */
	@Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
	public ReversalView readReversal(String warehouse, String handover, String request) {
		var scope = scope(warehouse, false);
		require(grants(warehouse).readable(), "当前仓库没有转换交仓查看权限");
		checkReversalKeys(handover, request);
		assertReversalReady();
		var view = decode(mapper.readReversal(scope.tenant(), scope.factory(), warehouse, handover, request), ReversalView.class);
		if (view != null) {
			checkReversal(view, warehouse, handover, request);
		}
		return view;
	}

	/** 申请人以稳定原号冻结原实收或正式复位后的实际库存。重试读取已有同号结果。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public ReversalView requestReversal(String handover, ReversalApplication application) {
		require(application != null, "请填写红冲申请");
		String warehouse = application.warehouseCode();
		var scope = scope(warehouse, true);
		require(grants(warehouse).applyReverse(), "当前仓库没有转换实收红冲申请权限");
		String request = application.requestId();
		checkReversalKeys(handover, request);
		String reason = reversalReason(application.reason(), "申请");
		assertReversalReady();
		var raw = mapper.requestReversal(scope.tenant(), scope.factory(), warehouse, handover, request, reason,
				scope.actor(), scope.account(), IdWorker.getId());
		var view = decode(raw, ReversalView.class);
		checkReversal(view, warehouse, handover, request);
		require(scope.actor().toString().equals(view.applicantId()) && reason.equals(view.reason()),
				"该红冲原号的申请人或原因与本次不一致，请核对原回执");
		return view;
	}

	/** 岗位按本仓逐次核权，异岗及原申请人身份再由数据库冻结凭证校验。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public ReversalView decideReversal(String handover, String request, ReversalDecision decision) {
		require(decision != null && decision.action() != null, "请选择红冲处理动作");
		String action = decision.action();
		String status = switch (action) {
			case "POST" -> "POSTED";
			case "REJECT" -> "REJECTED";
			case "WITHDRAW" -> "WITHDRAWN";
			default -> throw new CheckedException("请选择有效的红冲处理动作");
		};
		String warehouse = decision.warehouseCode();
		var scope = scope(warehouse, true);
		var grants = grants(warehouse);
		require("WITHDRAW".equals(action) ? grants.applyReverse() : grants.review(), "当前仓库没有该红冲办理权限");
		checkReversalKeys(handover, request);
		String reason = reversalReason(decision.reason(), "处理");
		assertReversalReady();
		String raw;
		if (mapper.returnedReversalInstalled()) {
			String detailIds = reversalDetailIds(scope, warehouse, handover, request, action);
			raw = mapper.decideReturnedReversal(scope.tenant(), scope.factory(), warehouse, handover, request, action,
					reason, scope.actor(), scope.account(), detailIds);
		} else {
			raw = mapper.decideReversal(scope.tenant(), scope.factory(), warehouse, handover, request, action, reason,
					scope.actor(), scope.account());
		}
		var view = decode(raw, ReversalView.class);
		checkReversal(view, warehouse, handover, request);
		require(status.equals(view.status()) && scope.actor().toString().equals(view.reviewedById())
				&& reason.equals(view.reviewReason()), "该红冲原号办理结果与本次不一致，请核对原回执");
		return view;
	}

	/** 按已冻结的实际份额给新增出库行分配身份，首行沿用红冲主键。数据库锁内再次核对份额。 */
	private String reversalDetailIds(Scope scope, String warehouse, String handover, String request, String action) {
		var ids = new StringJoiner(",", "{", "}");
		if ("POST".equals(action)) {
			var raw = mapper.readReversal(scope.tenant(), scope.factory(), warehouse, handover, request);
			var original = decode(raw, ReversalView.class);
			checkReversal(original, warehouse, handover, request);
			if ("PENDING".equals(original.status()) && original.warehouseStockRows() != null) {
				for (int index = 1; index < original.warehouseStockRows().size(); index++) {
					ids.add(Long.toString(IdWorker.getId()));
				}
			}
		}
		return ids.toString();
	}

	/** 沿原 WMS 标识规则核批次和条码，自原量保留精确十进制口径。 */
	private boolean precheckIdentifiers(View original) {
		String originalQuantity = original.quantity();
		require(originalQuantity != null && originalQuantity.matches(QUANTITY_PATTERN),
				"原转换产出数量无法核对");
		return precheckIdentifiers(original, new BigDecimal(originalQuantity));
	}

	/** 整收核原产出量，分收按本笔实际量核同一物料和标识合同。 */
	private boolean precheckIdentifiers(View original, BigDecimal quantity) {
		double compatible = quantity.doubleValue();
		require(quantity.signum() > 0 && Double.isFinite(compatible)
				&& BigDecimal.valueOf(compatible).compareTo(quantity) == 0,
				"原转换数量超出现有 WMS 库存可精确表达的范围");
		var policy = identifiers.resolveEffective("product", original.materialCode());
		boolean serial = policy != null && Boolean.TRUE.equals(policy.getSerialManaged());
		require(!serial || quantity.compareTo(BigDecimal.ONE) == 0, "单件管理物料须按原件数量 1 交仓");
		if (original.outputSpecKey() != null) {
			require(serial == "SN".equals(original.objectType()), "原联产实物类型与本仓当前单件管理规则不一致");
		}
		var detail = new WmsInBillDetailEntity();
		detail.setMatCode(original.materialCode());
		detail.setMatUnit(original.unit());
		detail.setMatBatch(original.batch());
		detail.setMatBarcode(original.identifier());
		detail.setMatNum(compatible);
		identifiers.validateInbound("product", detail);
		return serial;
	}

	/** 在同一事务确认标识规则和原件。策略更新或实物流转锁冲突时保留原号。 */
	private View post(Scope scope, View original, String site, String scanned, String container) {
		var tx = new TransactionTemplate(transactions);
		tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
		return tx.execute(status -> {
			require(mapper.lockReceiptPolicy(), "仓库标识规则正在维护，请按交仓原号再试");
			boolean serial = precheckIdentifiers(original);
			String raw = mapper.receive(scope.tenant(), scope.factory(), original.requestId(), original.warehouseCode(),
					site, scanned, container, scope.actor(), scope.account(), IdWorker.getId(), serial);
			var result = decode(raw, View.class);
			checkRecord(result, original.warehouseCode(), original.requestId());
			require(Objects.equals(original.holdId(), result.holdId()) && Objects.equals(original.stockId(), result.stockId())
					&& Objects.equals(original.outputId(), result.outputId()) && Objects.equals(original.executionId(), result.executionId())
					&& Objects.equals(original.materialCode(), result.materialCode())
					&& Objects.equals(original.quantity(), result.quantity()) && Objects.equals(original.unit(), result.unit())
					&& Objects.equals(original.qualityReleaseReceiptId(), result.qualityReleaseReceiptId())
					&& Objects.equals(original.outputSpecKey(), result.outputSpecKey())
					&& Objects.equals(original.equivalentUnit(), result.equivalentUnit())
					&& Objects.equals(original.equivalentQuantity(), result.equivalentQuantity())
					&& Objects.equals(original.remainderFingerprint(), result.remainderFingerprint())
					&& Objects.equals(original.releasedQuantity(), result.releasedQuantity())
					&& Objects.equals(original.supplyConsumedQuantity(), result.supplyConsumedQuantity())
					&& Objects.equals(original.releasedEquivalentQuantity(), result.releasedEquivalentQuantity())
					&& Objects.equals(original.releasedInput(), result.releasedInput())
					// 余量交仓核对冻结的整组原份额，等量但来源不同须将本次收货回滚。
					&& (original.remainderFingerprint() == null || Objects.equals(original.shares(), result.shares()))
					&& scanned.equals(result.identifier()), "转换实收回证与原产出及数量不一致");
			checkPosted(result, site, container);
			return result;
		});
	}

	private void checkPosted(View view, String site, String container) {
		require(!"REVERSED".equals(view.warehouseStatus()), "原实收已红冲，请查回执");
		require("POSTED".equals(view.status()) && "RECEIVED".equals(view.warehouseStatus())
				&& site.equals(view.siteCode()) && Objects.equals(container, optionalContainer(view.containerCode()))
				&& idText(view.receiptId()) && idText(view.inBillId()) && idText(view.wmsStockId())
				&& idText(view.wmsInFlowId()) && idText(view.mesOutFlowId())
				&& view.inBillNo() != null && !view.inBillNo().isBlank() && view.receivedAt() != null,
				"该原号的实收位置或实际库存流水与本次确认不一致，请核对原回证");
	}

	private boolean idText(String value) {
		return value != null && value.matches("[1-9][0-9]{0,18}");
	}

	private String requiredCode(String value, int maxLength, String message) {
		require(value != null && !value.isBlank() && value.length() <= maxLength && value.equals(value.strip())
				&& value.codePoints().noneMatch(Character::isISOControl), message);
		return value;
	}

	private String optionalContainer(String value) {
		return value == null || value.isEmpty() ? null : requiredCode(value, 100, "请输入本仓有效接收容器");
	}

	private Scope scope(String warehouse, boolean write) {
		require(warehouse != null && !warehouse.isBlank() && warehouse.length() <= 100 && warehouse.equals(warehouse.strip()),
				"请选择实际接收仓库");
		access.requireFactory(write);
		var actor = SecurityUtils.getUser();
		String account = actor.getUsername();
		require(account != null && !account.isBlank() && account.length() <= 100, "当前岗位账号无法核对");
		return new Scope(TenantContextHolder.getTenantId(), FactoryContextHolder.getFactoryCode(), actor.getId(), account);
	}

	/** 查看可沿原成品单查看或持有实际仓的受理/作废岗位。动作权限单独核。 */
	private Grants grants(String warehouse) {
		var read = checks(BILL_FAMILY, "view", warehouse, "wms_bill_view_product", "wms_bill_view_in_product");
		var accept = checks(NOTICE_FAMILY, "inout", warehouse, "wms_notice_inout_product");
		var cancel = checks(NOTICE_FAMILY, "del", warehouse, "wms_notice_del_product");
		var review = checks(BILL_FAMILY, "review", warehouse, "wms_bill_review_product", "wms_bill_review_in_product");
		var direct = checks(BILL_FAMILY, "add_review", warehouse, "wms_bill_add_review_product", "wms_bill_add_review_in_product");
		var add = checks(BILL_FAMILY, "add", warehouse, "wms_bill_add_product", "wms_bill_add_in_product");
		var edit = checks(BILL_FAMILY, "edit", warehouse, "wms_bill_edit_product", "wms_bill_edit_in_product");
		proofs.prefetch(Stream.of(read, accept, cancel, review, direct, add, edit).flatMap(List::stream).toList());
		return new Grants(allowed(read), allowed(accept), allowed(cancel), allowed(review), allowed(direct),
				allowed(add) || allowed(edit));
	}

	private List<Check> checks(String family, String action, String warehouse, String... permissionsToCheck) {
		return Stream.of(permissionsToCheck).flatMap(base -> Stream.of(base, base + "_" + warehouse))
				.filter(permissions::hasPermission)
				.map(permission -> new Check(family, action, warehouse, permission))
				.toList();
	}

	private boolean allowed(List<Check> checks) {
		return checks.stream().anyMatch(check -> proofs.hasProof(check.family(), check.action(), check.warehouseCode(), check.permission()));
	}

	private boolean ready() {
		return mapper.installed() && mapper.ready();
	}

	private boolean receivingReady() {
		return mapper.receiptInstalled() && mapper.receiptReady();
	}

	private boolean firstSplitPreviewReady() {
		return mapper.firstSplitPreviewInstalled() && mapper.firstSplitPreviewReady();
	}

	private boolean splitReceiptReady() {
		return mapper.splitReceiptInstalled() && mapper.splitReceiptReady();
	}

	private void assertSplitReceiptReady() {
		require(splitReceiptReady(), "当前环境尚未完整部署分次实收及逐笔红冲");
	}

	private boolean splitLineageReady() {
		return mapper.splitLineageInstalled() && mapper.splitLineageReady();
	}

	private boolean splitClosureReady() {
		return mapper.splitClosureInstalled() && mapper.splitClosureReady();
	}

	private boolean reversalReady() {
		return mapper.reversalInstalled() && mapper.reversalReady();
	}

	private boolean lineageReady() {
		return mapper.lineageInstalled() && mapper.lineageReady();
	}

	private void assertReversalReady() {
		require(reversalReady(), "当前环境尚未部署转换实收红冲或必要保护未启用");
	}

	private void assertReady() {
		require(ready(), "当前环境尚未部署转换交仓专用账或必要保护未启用");
	}

	private View readOriginal(Scope scope, String warehouse, String request) {
		var view = decode(mapper.read(scope.tenant(), scope.factory(), request, warehouse), View.class);
		if (view != null) {
			checkRecord(view, warehouse, request);
		}
		return view;
	}

	/** 分收仅沿有据放行余量。读原回证不要求仍有可收库存。 */
	private View splitOriginal(Scope scope, String warehouse, String handover) {
		var original = readOriginal(scope, warehouse, handover);
		require(original != null && "TRANSFORM_NG_RELEASE".equals(original.originType())
				&& splitFingerprint(original.remainderFingerprint()) && idText(original.holdId())
				&& idText(original.stockId()) && idText(original.warehouseNoticeId()), "未找到同仓有据的放行余量交仓原件");
		return original;
	}

	private SplitReceipt findSplitReceipt(Scope scope, String warehouse, String handover, String request) {
		return decode(mapper.readSplitReceipt(scope.tenant(), scope.factory(), handover, warehouse, request), SplitReceipt.class);
	}

	private boolean splitFingerprint(String fingerprint) {
		return fingerprint != null && fingerprint.matches("[0-9a-f]{64}");
	}

	/** 请求使用原十进制文本，拒绝 JSON 数字，避免调用端已舍入的数量当成精确确认。 */
	private BigDecimal splitPostingQuantity(JsonNode value) {
		require(value != null && value.isTextual(), "实收量及预计扣前量须使用精确十进制文本");
		return remainderQuantity(value.textValue(), false);
	}

	private void checkSplitReceiptKey(String handover, String request) {
		checkRequest(handover);
		require(request != null && request.matches(REQUEST_ID_PATTERN) && !request.equals(handover), "请使用独立、完整的分收原号");
	}

	private void checkSplitReversalKeys(String handover, String receipt, String reversal) {
		checkSplitReceiptKey(handover, receipt);
		checkReversalKeys(handover, reversal);
		require(!reversal.equals(receipt) && !reversal.equals(handover), "请使用独立的分收红冲申请原号");
	}

	/** 返回的库内证据必须与读取同一业务快照时取得的本笔原回证一致。 */
	private void checkSplitLineage(SplitLineage lineage, SplitReceipt receipt) {
		require(lineage != null && receipt.requestId().equals(lineage.requestId())
				&& receipt.receiptRequestId().equals(lineage.receiptRequestId())
				&& receipt.receiptId().equals(lineage.receiptId()) && receipt.holdId().equals(lineage.holdId())
				&& receipt.warehouseCode().equals(lineage.warehouseCode()) && receipt.unit().equals(lineage.unit())
				&& receipt.quantity().equals(lineage.quantity()) && lineage.status() != null
				&& lineage.reasons() != null && lineage.currentStocks() != null && lineage.movements() != null,
				"库存流向与本笔实收原回证不一致");
		boolean review = switch (lineage.status()) {
			case "DIRECT_REVIEW", "RESTORED_REVIEW" -> true;
			case "MOVED_REVIEW", "BLOCKED", "REVERSED" -> false;
			default -> throw new CheckedException("库存流向返回了未识别的状态");
		};
		require(review == lineage.canReverse(), "库存流向的实物资格与当前状态不一致");
		if (review) {
			require(!lineage.restricted() && !lineage.truncated() && !lineage.currentStocks().isEmpty()
					&& lineage.currentStocks().size() <= MAX_SPLIT_REVERSE_STOCK_ROWS
					&& (!"DIRECT_REVIEW".equals(lineage.status()) || lineage.currentStocks().size() == 1)
					&& lineage.movements().stream().anyMatch(move -> "ROOT_RECEIPT".equals(move.kind())
							&& receipt.receiptId().equals(move.flowId()) && receipt.billNo().equals(move.billNo())),
					"库存流向缺少可用于红冲的本笔出生原件");
			var ids = new HashSet<String>();
			BigDecimal quantity = BigDecimal.ZERO;
			for (var stock : lineage.currentStocks()) {
				require(idText(stock.stockId()) && ids.add(stock.stockId()) && receipt.siteCode().equals(stock.siteCode())
						&& Objects.equals(receipt.containerCode(), stock.containerCode()) && receipt.unit().equals(stock.unit()),
						"实物尚未全部归回本笔分收的原库位和原容器");
				quantity = quantity.add(remainderQuantity(stock.quantity(), false));
			}
			require(quantity.compareTo(remainderQuantity(receipt.quantity(), false)) == 0, "实际原位余量与本笔实收量不一致");
		}
	}

	/** 预约、待收和净收应核平；每笔原始回证仍沿同一冻结交仓和本仓。 */
	private void checkSplitPage(SplitPage result, View original, int page, int size) {
		require(original.requestId().equals(result.requestId()) && original.holdId().equals(result.holdId())
				&& original.stockId().equals(result.stockId()) && original.warehouseCode().equals(result.warehouseCode())
				&& Objects.equals(original.identifier(), result.identifier()) && Objects.equals(original.materialCode(), result.materialCode())
				&& Objects.equals(original.unit(), result.unit()) && splitFingerprint(result.originFingerprint())
				&& result.total() != null && result.total() >= 0 && result.records() != null
				&& result.records().size() == Math.min(size, Math.max(0, result.total() - (long) (page - 1) * size)),
				"分收清单与原交仓或分页范围不一致");
		BigDecimal reserved = remainderQuantity(result.reservedQuantity(), false);
		BigDecimal remaining = remainderQuantity(result.remainingQuantity(), true);
		BigDecimal received = remainderQuantity(result.netReceivedQuantity(), true);
		require(reserved.compareTo(remainderQuantity(original.quantity(), false)) == 0
				&& remaining.add(received).compareTo(reserved) == 0, "本次回读的原预约、待收和净收无法核平");
		String state = Objects.toString(result.state(), "OPEN");
		boolean closed = switch (state) {
			case "OPEN" -> false;
			case "WMS_CLOSED", "RELEASED" -> true;
			default -> throw new CheckedException("原分收清单返回未知状态");
		};
		require(closed ? "CANCELED".equals(original.warehouseStatus()) && result.total() > 0 && received.signum() == 0
				&& ("RELEASED".equals(state) ? "RELEASED".equals(original.status()) : "HELD".equals(original.status()))
				: "HELD".equals(original.status()) && "ACCEPTED".equals(original.warehouseStatus()),
				"分收清单当前状态与原交仓通知不一致");
		var ids = new HashSet<String>();
		var requests = new HashSet<String>();
		var sequences = new HashSet<Integer>();
		for (var receipt : result.records()) {
			checkSplitReceipt(receipt, original, null);
			require(result.originFingerprint().equals(receipt.originFingerprint()) && receipt.sequenceNo() <= result.total()
					&& ids.add(receipt.receiptId()) && requests.add(receipt.receiptRequestId()) && sequences.add(receipt.sequenceNo()),
					"分收清单包含相异、重复或超出范围的原回证");
			require(!closed || (receipt.reversal() != null && "POSTED".equals(receipt.reversal().status())),
					"已结束的分收历史缺少本笔实际红冲凭证");
		}
	}

	/** 关闭资格和历史回执都要绑定同一仓库通知及原库存，旧普通作废不套用分收关闭语义。 */
	private void checkSplitClosure(SplitClosure closure, SplitPage page, View original, String state) {
		require(closure != null && original.requestId().equals(closure.requestId()) && original.holdId().equals(closure.holdId())
				&& original.warehouseNoticeId().equals(closure.noticeId()) && original.stockId().equals(closure.stockId())
				&& original.warehouseCode().equals(closure.warehouseCode()) && original.unit().equals(closure.unit())
				&& page.originFingerprint().equals(closure.originFingerprint()) && closure.state() != null && closure.code() != null,
				"分收关单回证未关联同一原通知及实物库存");
		if ("BLOCKED".equals(closure.state())) {
			require("OPEN".equals(state) && closure.canceledAt() == null && closure.releasedAt() == null,
					"待关闭的分收回证包含异常终态");
			return;
		}
		require(page.total().equals(closure.receiptCount()) && page.total().equals(closure.postedReverseCount())
				&& Integer.valueOf(0).equals(closure.pendingReverseCount()) && "0".equals(page.netReceivedQuantity())
				&& page.reservedQuantity().equals(closure.reservedQuantity()), "分收关单核对未覆盖全部实收与红冲");
		if ("READY_TO_CLOSE".equals(closure.state())) {
			require("OPEN".equals(state) && "READY".equals(closure.code()) && page.reservedQuantity().equals(closure.remainingQuantity())
					&& closure.canceledAt() == null && closure.releasedAt() == null, "当前原通知不具备分收关单凭证");
			return;
		}
		require(state.equals(closure.state()) && "CLOSED".equals(closure.code())
				&& idText(closure.canceledById()) && Objects.equals(original.canceledById(), closure.canceledById())
				&& Objects.equals(original.canceledAt(), closure.canceledAt()) && closure.canceledAt() != null
				&& Objects.equals(original.cancelReason(), closure.cancelReason()) && closure.cancelReason() != null,
				"分收仓库关单实际回执不一致");
		require("RELEASED".equals(state) ? idText(closure.releasedById()) && closure.releasedAt() != null
				&& Objects.equals(original.releasedById(), closure.releasedById())
				&& Objects.equals(original.releasedAt(), closure.releasedAt()) && Objects.equals(original.releaseReason(), closure.releaseReason())
				: closure.releasedAt() == null && closure.releasedById() == null, "分收 MES 解除实际回执不一致");
	}

	/** 独立回证须含不可替换的两侧库存流水，并严格核原输入、物理量及共同当量。 */
	private void checkSplitReceipt(SplitReceipt receipt, View original, String request) {
		require(receipt != null && idText(receipt.receiptId()) && original.requestId().equals(receipt.requestId())
				&& original.holdId().equals(receipt.holdId()) && original.stockId().equals(receipt.stockId())
				&& original.warehouseNoticeId().equals(receipt.noticeId()) && original.warehouseCode().equals(receipt.warehouseCode())
				&& Objects.equals(original.identifier(), receipt.identifier()) && Objects.equals(original.unit(), receipt.unit())
				&& (request == null || request.equals(receipt.receiptRequestId())) && splitFingerprint(receipt.originFingerprint())
				&& receipt.sequenceNo() != null && receipt.sequenceNo() > 0 && idText(receipt.receivedById())
				&& receipt.receivedAt() != null && !receipt.receivedAt().isBlank()
				&& ("XHS-" + receipt.receiptId()).equals(receipt.billNo()) && receipt.receiptId().equals(receipt.wmsInFlowId())
				&& receipt.receiptId().equals(receipt.mesOutFlowId()), "实收回证与原交仓或两侧实际库存流水不一致");
		checkSplitReceiptKey(original.requestId(), receipt.receiptRequestId());
		requiredCode(receipt.siteCode(), 100, "分收回证缺实际接收库位");
		if (receipt.containerCode() != null) {
			requiredCode(receipt.containerCode(), 100, "分收回证的实际接收容器无效");
		}
		BigDecimal quantity = remainderQuantity(receipt.quantity(), false);
		BigDecimal before = remainderQuantity(receipt.beforeQuantity(), false);
		BigDecimal remaining = remainderQuantity(receipt.remainingQuantity(), true);
		BigDecimal reserved = remainderQuantity(original.quantity(), false);
		require(before.subtract(remaining).compareTo(quantity) == 0 && before.compareTo(reserved) <= 0,
				"实收回证的扣前量、实收量及待收余额不守恒");
		String shareUnit = original.equivalentUnit() == null ? original.unit() : original.equivalentUnit();
		BigDecimal reservedEquivalent = original.equivalentQuantity() == null ? reserved
				: positiveJointQuantity(original.equivalentQuantity());
		BigDecimal equivalent = remainderQuantity(receipt.equivalentQuantity(), false);
		require(Objects.equals(shareUnit, receipt.equivalentUnit())
				&& equivalent.multiply(reserved).compareTo(reservedEquivalent.multiply(quantity)) == 0,
				"实际分收共同当量与原交仓的冻结换算不一致");
		checkFrozenShareSubset(original.shares(), receipt.shares(), equivalent);
		if (receipt.reversal() != null) {
			checkSplitReversal(receipt.reversal(), receipt, null, original);
		}
	}

	private void checkLinkedSplitReversal(Scope scope, String warehouse, String handover, String request, SplitReversalView result) {
		require(result != null && request.equals(result.reversalRequestId()) && handover.equals(result.requestId())
				&& warehouse.equals(result.warehouseCode()), "没有查到同仓同原号的分收红冲凭证");
		checkSplitReversalKeys(handover, result.receiptRequestId(), request);
		var original = splitOriginal(scope, warehouse, handover);
		var receipt = findSplitReceipt(scope, warehouse, handover, result.receiptRequestId());
		checkSplitReceipt(receipt, original, result.receiptRequestId());
		checkSplitReversal(result, receipt, request, original);
	}

	/** 红冲的原实收和来源不能更换，过账后须见同一红冲主键的出库和恢复流水。 */
	private void checkSplitReversal(SplitReversalView result, SplitReceipt receipt, String request, View original) {
		require(result != null && idText(result.id()) && !result.id().equals(receipt.receiptId())
				&& receipt.requestId().equals(result.requestId()) && receipt.receiptRequestId().equals(result.receiptRequestId())
				&& receipt.holdId().equals(result.holdId()) && receipt.warehouseCode().equals(result.warehouseCode())
				&& receipt.receiptId().equals(result.receiptId()) && receipt.unit().equals(result.unit())
				&& (request == null || request.equals(result.reversalRequestId())) && idText(result.applicantId())
				&& result.appliedAt() != null && !result.appliedAt().isBlank()
				&& Objects.equals(receipt.shares(), result.shares())
				&& remainderQuantity(receipt.quantity(), false).compareTo(remainderQuantity(result.quantity(), false)) == 0,
				"分收红冲凭证与原实收、数量、岗位或冻结的来源份额不一致");
		checkSplitReversalKeys(receipt.requestId(), receipt.receiptRequestId(), result.reversalRequestId());
		checkSplitReversalDecision(result);
		checkSplitReversalStocks(result, receipt);
		if ("POSTED".equals(result.status())) {
			BigDecimal before = remainderQuantity(result.beforeQuantity(), true);
			BigDecimal after = remainderQuantity(result.remainingQuantity(), false);
			require(("XSR-" + result.id()).equals(result.billNo()) && result.id().equals(result.wmsOutFlowId())
					&& result.id().equals(result.mesReturnFlowId())
					&& before.add(remainderQuantity(receipt.quantity(), false)).compareTo(after) == 0
					&& after.compareTo(remainderQuantity(original.quantity(), false)) <= 0,
					"分收红冲缺实际仓库出流、MES 原库存回流或待收恢复量");
		} else {
			require(result.billNo() == null && result.wmsOutFlowId() == null && result.mesReturnFlowId() == null
					&& result.beforeQuantity() == null && result.remainingQuantity() == null, "未正式过账的分收红冲出现库存凭证");
		}
	}

	/** 多份归回实物必须保持原库位、容器和实际总量；参加过账的份额各有独立出库明细及流水。 */
	private void checkSplitReversalStocks(SplitReversalView result, SplitReceipt receipt) {
		var rows = result.warehouseStockRows();
		if (rows == null) {
			return;
		}
		require(rows.size() >= 2 && rows.size() <= MAX_SPLIT_REVERSE_STOCK_ROWS, "多份红冲未提供完整的冻结库存行");
		var stocks = new HashSet<String>();
		var flows = new HashSet<String>();
		boolean posted = "POSTED".equals(result.status());
		BigDecimal total = BigDecimal.ZERO;
		for (var row : rows) {
			require(row != null && idText(row.stockId()) && stocks.add(row.stockId()) && receipt.siteCode().equals(row.siteCode())
					&& Objects.equals(receipt.containerCode(), row.containerCode()), "冻结库存重复或与原接收库位、容器不一致");
			require(posted ? idText(row.wmsOutFlowId()) && row.wmsOutFlowId().equals(row.warehouseOutDetailId())
					&& flows.add(row.wmsOutFlowId()) : row.wmsOutFlowId() == null && row.warehouseOutDetailId() == null,
					"分收红冲逐份出库的明细或实际流水不完整");
			total = total.add(remainderQuantity(row.quantity(), false));
		}
		require(total.compareTo(remainderQuantity(receipt.quantity(), false)) == 0
				&& (!posted || result.id().equals(rows.get(0).wmsOutFlowId())), "多份红冲总量或第一条正式流水与原申请不一致");
	}

	private void checkSplitReversalDecision(SplitReversalView result) {
		require(result.status() != null && Set.of("PENDING", "POSTED", "REJECTED", "WITHDRAWN").contains(result.status())
				&& result.reason() != null && reversalReason(result.reason(), "申请").equals(result.reason()), "分收红冲申请凭证不完整");
		if ("PENDING".equals(result.status())) {
			require(result.reviewedById() == null && result.reviewedAt() == null && result.reviewReason() == null,
					"待复核申请不应存在办理结果");
			return;
		}
		require(idText(result.reviewedById()) && result.reviewedAt() != null && !result.reviewedAt().isBlank()
				&& result.reviewReason() != null && reversalReason(result.reviewReason(), "处理").equals(result.reviewReason())
				&& ("WITHDRAWN".equals(result.status()) == result.applicantId().equals(result.reviewedById())),
				"分收红冲办理人、异岗或撤回原申请人凭证不一致");
	}

	private void checkRequest(String request) {
		require(request != null && request.matches(REQUEST_ID_PATTERN), "请使用完整的转换交仓原号");
	}

	private void checkReversalKeys(String handover, String request) {
		checkRequest(handover);
		require(request != null && request.matches(REQUEST_ID_PATTERN), "请使用完整的红冲申请原号");
	}

	private String reversalReason(String reason, String action) {
		String trimmed = reason == null ? "" : reason.strip();
		return requiredCode(trimmed, MAX_REASON_LENGTH, "请填写 1 至 300 字的红冲" + action + "原因");
	}

	/** 校验当前授权仓和双原号，通过回证必须同时含仓库与 MES 的实际流水。 */
	private void checkReversal(ReversalView view, String warehouse, String handover, String request) {
		require(view != null && warehouse.equals(view.warehouseCode()) && handover.equals(view.handoverRequestId())
				&& request != null && request.equals(view.requestId()) && idText(view.id()) && idText(view.receiptId())
				&& idText(view.applicantId()) && view.status() != null && view.requestedAt() != null
				&& view.quantity() != null && view.unit() != null, "红冲凭证与原实收、申请号或目标仓不一致");
		boolean valid = switch (view.status()) {
			case "PENDING" -> true;
			case "REJECTED", "WITHDRAWN" -> idText(view.reviewedById()) && view.reviewedAt() != null;
			case "POSTED" -> idText(view.reviewedById()) && view.reviewedAt() != null
					&& ("XRV-" + view.id()).equals(view.billNo()) && idText(view.wmsOutFlowId()) && idText(view.mesReturnFlowId());
			default -> false;
		};
		require(valid, "红冲办理结果或实际流水凭证不完整");
		BigDecimal equivalent = readJointEquivalent(view.outputSpecKey(), view.equivalentUnit(), view.equivalentQuantity());
		checkRemainder(view.quantity(), equivalent, view.releasedQuantity(), view.supplyConsumedQuantity(),
				view.releasedEquivalentQuantity(), view.remainderFingerprint());
		if (view.releasedInput() != null) {
			checkReleasedInput(view.releasedInput());
		}
		checkReversalStockRows(view);
	}

	/** 核对同源冻结库存、正式回位凭证及数量。跨仓调拨只回读原实收仓的索引。 */
	private void checkReversalStockRows(ReversalView view) {
		var rows = view.warehouseStockRows();
		var allocationFlows = view.allocationFlowIds();
		require(allocationFlows == null || allocationFlows.size() != 1, "跨仓回位须同时保留原仓发出与回仓流水");
		var references = Stream.of(view.returnMoveIds(), view.returnRelabelIds(), view.qualityOperationIds(),
				allocationFlows).filter(Objects::nonNull).toList();
		require(references.stream().allMatch(this::validReturnReferences), "仓内复位、质量放行或跨仓回位凭证不完整");
		boolean hasReturnEvidence = references.stream().anyMatch(ids -> !ids.isEmpty());
		if (rows == null) {
			require(!hasReturnEvidence, "复位凭证缺少实际冻结库存");
			return;
		}
		require(hasReturnEvidence && !rows.isEmpty() && rows.size() <= MAX_REVERSAL_STOCK_ROWS
				&& view.quantity().matches(QUANTITY_PATTERN), "复位库存或正式复位凭证不完整");
		boolean posted = "POSTED".equals(view.status());
		var seenStocks = new HashSet<String>();
		var seenFlows = new HashSet<String>();
		var quantity = BigDecimal.ZERO;
		for (var row : rows) {
			require(row != null && idText(row.stockId()) && seenStocks.add(row.stockId()) && row.quantity() != null
					&& row.quantity().length() <= MAX_STOCK_DECIMAL_LENGTH && row.quantity().matches("[0-9]+(\\.[0-9]+)?")
					&& row.siteCode() != null && !row.siteCode().isBlank(),
					"复位库存行、数量或原库位不完整");
			var rowQuantity = new BigDecimal(row.quantity());
			require(rowQuantity.signum() > 0, "复位库存行的有效数量必须大于零");
			quantity = quantity.add(rowQuantity);
			if (posted) {
				require(idText(row.outFlowId()) && seenFlows.add(row.outFlowId()) && row.outFlowId().equals(row.outDetailId()),
						"复位库存行实际出库明细或流水不匹配");
			} else {
				require(row.outFlowId() == null && row.outDetailId() == null, "红冲未完成时不存在正式出库凭证");
			}
		}
		require(quantity.compareTo(new BigDecimal(view.quantity())) == 0
				&& (!posted || view.wmsOutFlowId().equals(rows.get(0).outFlowId())), "复位红冲的库存份额与原实收或首条流水不符");
	}

	/** 核对本种业务凭证的永久主键，防止同一条凭证被重复列出。 */
	private boolean validReturnReferences(List<String> ids) {
		return ids.stream().allMatch(this::idText) && new HashSet<>(ids).size() == ids.size();
	}

	/** 任何成功回读都必须仍指向本次授权仓及所选原件。 */
	private void checkRecord(View view, String warehouse, String request) {
		require(view != null && warehouse.equals(view.warehouseCode()) && view.requestId() != null
				&& (request == null || Objects.equals(request, view.requestId())), "转换交仓回执与请求原号或目标仓不一致");
		checkHandoverRound(view);
		BigDecimal equivalent = readJointEquivalent(view.outputSpecKey(), view.equivalentUnit(), view.equivalentQuantity());
		if (equivalent != null) {
			checkJointShares(view, equivalent);
		}
		if (view.releasedInput() != null) {
			checkDescendantSource(view);
			if (equivalent == null) {
				checkShares(view, remainderQuantity(view.quantity(), false), false);
			}
		} else {
			require(view.shares() != null && !view.shares().isEmpty()
					&& view.shares().stream().allMatch(share -> share != null && share.isObject()
							&& idText(share.path("sourceReportId").textValue())
							&& !share.hasNonNull("qualityOriginCaseId") && !share.hasNonNull("qualityReleaseReceiptId")
							&& !share.hasNonNull("sourceBirthFlowId")),
					"缺少直接投入的实际报工或再次转换放行证据");
		}
		checkRemainder(view.quantity(), equivalent, view.releasedQuantity(), view.supplyConsumedQuantity(),
				view.releasedEquivalentQuantity(), view.remainderFingerprint());
		if (view.remainderFingerprint() != null) {
			require("TRANSFORM_NG_RELEASE".equals(view.originType()) && idText(view.qualityCaseId())
					&& idText(view.qualityReleaseReceiptId()), "余量实收缺原质量案或放行回执");
			require(view.shares() != null && !view.shares().isEmpty() && view.shares().stream().allMatch(share ->
					share != null && idText(share.path("inputId").textValue()) && idText(share.path("sourceStockId").textValue())
							&& idText(share.path("outFlowId").textValue())), "余量实收缺原投入、库存或出库流水");
			if (equivalent == null) {
				checkShares(view, new BigDecimal(view.quantity()), false);
			}
		}
		if (view.reversal() != null) {
			checkReversal(view.reversal(), warehouse, view.requestId(), view.reversalRequestId());
			require(Objects.equals(view.receiptId(), view.reversal().receiptId())
					&& Objects.equals(view.reversalState(), view.reversal().status())
					&& Objects.equals(view.outputSpecKey(), view.reversal().outputSpecKey())
					&& Objects.equals(view.equivalentUnit(), view.reversal().equivalentUnit())
					&& Objects.equals(view.equivalentQuantity(), view.reversal().equivalentQuantity())
					&& Objects.equals(view.quantity(), view.reversal().quantity())
					&& Objects.equals(view.unit(), view.reversal().unit())
					&& Objects.equals(view.remainderFingerprint(), view.reversal().remainderFingerprint())
					&& Objects.equals(view.releasedQuantity(), view.reversal().releasedQuantity())
					&& Objects.equals(view.supplyConsumedQuantity(), view.reversal().supplyConsumedQuantity())
					&& Objects.equals(view.releasedEquivalentQuantity(), view.reversal().releasedEquivalentQuantity())
					&& Objects.equals(view.releasedInput(), view.reversal().releasedInput()),
					"复位红冲凭证与原实收实物、当量或状态不一致");
		}
	}

	/** 旧实收不含联产字段。新字段必须完整，且共同当量不能缺失或用实物量补造。 */
	private BigDecimal readJointEquivalent(String specification, String unit, String quantity) {
		if (specification == null && unit == null && quantity == null) {
			return null;
		}

		requiredCode(specification, 100, "联产交仓缺原工程产出规格");
		requiredCode(unit, 100, "联产交仓缺共同当量单位");
		return positiveJointQuantity(quantity);
	}

	/** 联产实物按原生单位收货，来源只在共同单位内逐边加总。 */
	private void checkJointShares(View view, BigDecimal equivalent) {
		require(Set.of("SN", "BATCH", "TRAVELER").contains(Objects.toString(view.objectType(), "")), "联产收货缺原实物对象");
		if ("TRANSFORM_NG_RELEASE".equals(view.originType())) {
			require(idText(view.qualityCaseId()) && idText(view.qualityReleaseReceiptId()), "联产放行原案或回执缺失");
		} else {
			require(view.originType() == null && view.qualityCaseId() == null && view.qualityReleaseReceiptId() == null,
					"联产实际库存来源类型不一致");
		}

		checkShares(view, equivalent, true);
	}

	/** 普通放行分配核原实物单位，联产按共同当量核原分配边。 */
	private void checkShares(View view, BigDecimal expected, boolean joint) {
		require(view.shares() != null && !view.shares().isEmpty() && view.shares().size() <= 50, "转换收货缺原来源分配");
		var ids = new HashSet<String>();
		BigDecimal total = BigDecimal.ZERO;
		for (var share : view.shares()) {
			require(share != null && share.isObject() && idText(share.path("allocationId").textValue())
					&& ids.add(share.path("allocationId").textValue()), "转换收货来源分配边无效或重复");
			String allocated = share.path("equivalentQuantity").textValue();
			total = total.add(joint ? positiveJointQuantity(allocated) : remainderQuantity(allocated, false));
		}
		require(total.compareTo(expected) == 0, "转换收货来源分配合计与原收货份额不一致");
	}

	/** 本次直接分配决定后继实收量。上游放行自身的分配只用于追溯。 */
	private void checkDescendantSource(View view) {
		var input = view.releasedInput();
		checkReleasedInput(input);
		require(view.shares() != null && view.shares().size() == 1 && view.shares().get(0) != null,
				"后继产出缺唯一实际投入");
		for (ReleasedInput level = input; level != null; level = level.parent()) {
			require(!level.sourceExecutionId().equals(view.executionId()) && !level.sourceOutputId().equals(view.outputId())
					&& !level.sourceOutputStockId().equals(view.stockId()) && !Objects.equals(view.stockId(), level.sourceStockId())
					&& !level.qualityOriginCaseId().equals(view.qualityCaseId())
					&& !level.qualityReleaseReceiptId().equals(view.qualityReleaseReceiptId()),
					"本次实收与上游放行身份重复");
		}
		var share = view.shares().get(0);
		String stockId = share.path("sourceStockId").textValue();
		String outFlowId = share.path("outFlowId").textValue();
		String quantity = share.path("inputQuantity").textValue();
		require(share.isObject() && share.path("sourceReportId").isNull()
				&& idText(share.path("inputId").textValue()) && idText(stockId) && idText(outFlowId)
				&& !input.sourceOutputStockId().equals(stockId) && !stockId.equals(view.stockId())
				&& (input.sourceStockId() == null || stockId.equals(input.sourceStockId()))
				&& !input.sourceBirthFlowId().equals(outFlowId)
				&& input.unit().equals(share.path("sourceUnit").textValue())
				&& input.qualityOriginCaseId().equals(share.path("qualityOriginCaseId").textValue())
				&& input.qualityReleaseReceiptId().equals(share.path("qualityReleaseReceiptId").textValue())
				&& input.sourceBirthFlowId().equals(share.path("sourceBirthFlowId").textValue())
				&& remainderQuantity(input.quantity(), false).compareTo(remainderQuantity(quantity, false)) == 0,
				"本次实际投入、放行案、出生流水或用量不一致");
	}

	/** 上游各层放行使用其本次分配和计量单位，只有最早一层存在实际原报工。 */
	private void checkReleasedInput(ReleasedInput first) {
		var releases = new HashSet<String>();
		var executions = new HashSet<String>();
		var stocks = new HashSet<String>();
		int level = 0;
		for (ReleasedInput input = first; input != null; input = input.parent()) {
			ReleasedInput parent = input.parent();
			require(++level <= MAX_RELEASE_LEVELS && idText(input.qualityOriginCaseId())
					&& idText(input.qualityReleaseReceiptId()) && releases.add(input.qualityReleaseReceiptId())
					&& idText(input.sourceBirthFlowId()) && idText(input.sourceExecutionId())
					&& executions.add(input.sourceExecutionId()) && idText(input.sourceOutputId())
					&& idText(input.sourceOutputStockId()), "再次转换的上游放行身份缺失、重复或超过核对深度");
			if (level > 1 || parent != null || input.sourceStockId() != null) {
				require(idText(input.sourceStockId()) && stocks.add(input.sourceStockId())
						&& !input.sourceStockId().equals(input.sourceOutputStockId()), "多层放行投入库存身份不一致");
			}
			requiredCode(input.unit(), 100, "原放行实物单位缺失");
			requiredCode(input.equivalentUnit(), 100, "原放行共同当量单位缺失");
			remainderQuantity(input.quantity(), false);
			var expected = positiveJointQuantity(input.equivalentQuantity());
			var shares = input.shares();
			require(shares != null && !shares.isEmpty() && shares.size() <= 50 && (parent == null || shares.size() == 1),
					"原放行缺本层实物分配");
			var allocations = new HashSet<String>();
			BigDecimal total = BigDecimal.ZERO;
			for (var share : shares) {
				require(share != null && idText(share.allocationId()) && allocations.add(share.allocationId())
						&& idText(share.sourceStockId()) && idText(share.outFlowId()), "原放行的分配凭证缺失或重复");
				requiredCode(share.sourceUnit(), 100, "上游实际库存单位缺失");
				if (parent == null) {
					require(idText(share.sourceReportId()), "最早放行来源缺实际报工");
				} else {
					require(share.sourceReportId() == null && share.sourceStockId().equals(parent.sourceStockId())
							&& share.sourceUnit().equals(parent.unit()) && !share.outFlowId().equals(parent.sourceBirthFlowId()),
							"上游直接投入与上一层放行库存或扣料流水不一致");
				}
				total = total.add(positiveJointQuantity(share.equivalentQuantity()));
			}
			require(total.compareTo(expected) == 0, "放行来源分配与本层原共同当量不一致");
		}
	}

	/** 余量单据和红冲单据均按同一放行原件核实物及共同当量。 */
	private void checkRemainder(String quantityValue, BigDecimal equivalent, String releasedValue, String suppliedValue,
			String releasedEquivalentValue, String fingerprint) {
		if (releasedValue == null && suppliedValue == null && releasedEquivalentValue == null && fingerprint == null) {
			return;
		}
		require(fingerprint != null && fingerprint.matches("[0-9a-f]{64}"), "放行余量依据摘要不完整");
		BigDecimal quantity = remainderQuantity(quantityValue, false);
		BigDecimal released = remainderQuantity(releasedValue, false);
		BigDecimal supplied = remainderQuantity(suppliedValue, true);
		require(quantity.add(supplied).compareTo(released) == 0, "放行、净供出和实收余量无法核平");
		if (equivalent == null) {
			require(releasedEquivalentValue == null, "普通放行余量的当量字段不一致");
		} else {
			BigDecimal releasedEquivalent = positiveJointQuantity(releasedEquivalentValue);
			require(equivalent.multiply(released).compareTo(releasedEquivalent.multiply(quantity)) == 0,
					"放行余量与原共同当量换算不一致");
		}
	}

	private BigDecimal remainderQuantity(String value, boolean zeroAllowed) {
		require(value != null && value.matches(QUANTITY_PATTERN), "放行余量必须以实际单位的精确数量记账");
		BigDecimal quantity = new BigDecimal(value);
		require(zeroAllowed || quantity.signum() > 0, "放行及实收量必须大于零");
		return quantity;
	}

	/** 放行实物量与冻结系数的乘积可有16位小数，全部精度用于核对来源份额。 */
	private BigDecimal positiveJointQuantity(String value) {
		require(value != null && value.matches(DERIVED_EQUIVALENT_PATTERN),
				"联产共同当量必须是精确十进制文本");
		BigDecimal amount = new BigDecimal(value);
		require(amount.signum() > 0, "联产共同当量必须大于零");
		return amount;
	}

	/** 同一实物允许逐轮办理，每轮须核自身原号，后续轮保留上一轮已冲销凭证。 */
	private void checkHandoverRound(View view) {
		Integer round = view.handoverRound();
		String previousRequest = view.previousHandoverRequestId();
		String previousReceipt = view.previousReceiptId();
		String previousReversal = view.previousReversalId();
		String previousBill = view.previousReversalBillNo();
		if (round == null || round == 1) {
			require(previousRequest == null && previousReceipt == null && previousReversal == null && previousBill == null,
					"首轮转换交仓的历史凭证不一致，请核对原号");
			return;
		}
		require(round > 1 && previousRequest != null && previousRequest.matches(REQUEST_ID_PATTERN)
				&& !previousRequest.equals(view.requestId()) && idText(previousReceipt) && !previousReceipt.equals(view.receiptId())
				&& idText(previousReversal) && !previousReversal.equals(view.reversalId())
				&& ("XRV-" + previousReversal).equals(previousBill), "转换交仓轮次或上一轮凭证不完整，请核对原号");
	}

	/** 同一个转换产出可多次交仓，流向必须仍关联所选轮次的真实实收，而非现存同码库存。 */
	private void checkLineage(LineageView lineage, View original) {
		require(lineage != null && original.requestId().equals(lineage.requestId())
				&& original.receiptId().equals(lineage.receiptId()) && original.inBillNo() != null
				&& original.inBillNo().equals(lineage.inBillNo()) && original.unit() != null
				&& original.unit().equals(lineage.unit()), "本仓流向凭证与所选实收原号不一致");
		require(lineage.status() != null && LINEAGE_STATUS.contains(lineage.status()) && lineage.restricted() != null
				&& lineage.truncated() != null && lineage.reasons() != null && lineage.stocks() != null
				&& lineage.movements() != null, "本仓流向凭证不完整，请重新查原号");
		for (LineageMovement movement : lineage.movements()) {
			checkLineageRelabelReversal(movement);
		}
		try {
			require(lineage.originalQuantity() != null && original.quantity() != null
					&& new BigDecimal(lineage.originalQuantity()).compareTo(new BigDecimal(original.quantity())) == 0,
					"本仓流向原始数量与实收凭证不一致");
		} catch (NumberFormatException error) {
			throw new CheckedException("本仓流向原始数量无法核对", error);
		}
	}

	/** 只有正式撤销换码节点能指向原换码凭证，单号须与实际撤销主键一致。 */
	private void checkLineageRelabelReversal(LineageMovement movement) {
		require(movement != null, "本仓流向缺少实际办理记录");
		String originalRelabelId = movement.reversalOfRelabelId();
		boolean serialRelabel = "SERIAL_RELABEL".equals(movement.kind());
		boolean reversalBill = serialRelabel && movement.billNo() != null && movement.billNo().startsWith("R480-");
		if (originalRelabelId == null && !reversalBill) {
			return;
		}
		require(reversalBill && idText(originalRelabelId) && idText(movement.id())
				&& !originalRelabelId.equals(movement.id()) && ("R480-" + movement.id()).equals(movement.billNo()),
				"本仓撤销换码流向与正式撤销单或原换码凭证不一致");
	}

	private <T> T decode(String raw, Class<T> type) {
		if (raw == null) {
			return null;
		}
		try {
			return json.readValue(raw, type);
		} catch (JsonProcessingException error) {
			throw new CheckedException("转换交仓原始凭证格式无法核对", error);
		}
	}

	private void require(boolean valid, String message) {
		if (!valid) {
			throw new CheckedException(message);
		}
	}

	/** 实际组织和实名演员从认证上下文取得。 */
	private record Scope(Long tenant, String factory, Long actor, String account) {
	}

	/** 岗位证明只在当前 HTTP 请求、当前原仓有效。 */
	private record Grants(boolean view, boolean accept, boolean cancel, boolean review, boolean direct, boolean applyReverse) {
		boolean readable() {
			return view || accept || cancel || review || applyReverse;
		}

		boolean canReceive() {
			return accept && (review || direct);
		}
	}
}
