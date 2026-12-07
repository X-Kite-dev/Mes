package com.kitex.mom.wms.service.special;

import cn.hutool.core.bean.BeanUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.mom.wms.api.feign.RemoteMesOutsourceAuthority;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.InspectionProgress;
import com.kitex.mom.wms.dto.WmsOutsourceMoveDTO.Dispatch;
import com.kitex.mom.wms.dto.WmsOutsourceMoveDTO.Eligible;
import com.kitex.mom.wms.dto.WmsOutsourceMoveDTO.Proof;
import com.kitex.mom.wms.dto.WmsSpecialMovementDTO.Action;
import com.kitex.mom.wms.dto.WmsSpecialMovementDTO.Command;
import com.kitex.mom.wms.dto.WmsSpecialMovementDTO.Direction;
import com.kitex.mom.wms.dto.WmsSpecialMovementDTO.Flow;
import com.kitex.mom.wms.dto.WmsSpecialMovementDTO.Kind;
import com.kitex.mom.wms.dto.WmsSpecialMovementDTO.OrderDocument;
import com.kitex.mom.wms.dto.WmsSpecialMovementDTO.StockCandidate;
import com.kitex.mom.wms.dto.WmsSpecialMovementDTO.StockPage;
import com.kitex.mom.wms.entity.WmsInoutFlowEntity;
import com.kitex.mom.wms.entity.WmsLiveStockEntity;
import com.kitex.mom.wms.entity.WmsOutBillDetailEntity;
import com.kitex.mom.wms.entity.WmsOutBillEntity;
import com.kitex.mom.wms.enums.InOutBillSourceEnum;
import com.kitex.mom.wms.mapper.WmsLiveStockMapper;
import com.kitex.mom.wms.service.WmsMaterialReservationService;
import com.kitex.mom.wms.service.WmsSalesStockReservationService;
import com.kitex.mom.wms.service.outBill.WmsOutBillFactory;
import com.kitex.mom.wms.service.special.WmsOutsourceMoveStore.Posted;
import com.kitex.mom.wms.service.special.WmsOutsourceMoveStore.Source;
import com.kitex.mom.wms.service.special.WmsOutsourceMoveStore.Staged;
import com.kitex.mom.wms.service.special.WmsSpecialAccess.Scope;
import com.kitex.mom.wms.util.WmsSerialStockGuard;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.kitex.mom.wms.service.special.WmsOutsourceMoveContext.BILL_TYPE;
import static com.kitex.mom.wms.service.special.WmsOutsourceMoveContext.DOCUMENT;
import static com.kitex.mom.wms.service.special.WmsOutsourceMoveContext.HANDOVER;
import static com.kitex.mom.wms.service.special.WmsOutsourceMoveContext.RETURN;
import static com.kitex.mom.wms.service.special.WmsSpecialExecutionContext.OUTSOURCE_OUTPUT;
import static com.kitex.mom.wms.service.special.WmsSpecialRules.field;
import static com.kitex.mom.wms.service.special.WmsSpecialRules.id;
import static com.kitex.mom.wms.service.special.WmsSpecialRules.number;
import static com.kitex.mom.wms.service.special.WmsSpecialRules.quantity;
import static com.kitex.mom.wms.service.special.WmsSpecialRules.require;
import static com.kitex.mom.wms.service.special.WmsSpecialRules.text;

/** 沿第 517 节原件办理合格出库和判退实退，使用原生库存扣减及实际出库凭证。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WmsOutsourceMoveService {

	private static final String QUALIFIED = "QUALIFIED";
	private static final String REJECTED = "REJECTED";
	private static final InspectionProgress WAITING = new InspectionProgress("WAITING_INSPECTION", null, null);
	private static final InspectionProgress UNAVAILABLE = new InspectionProgress("UNAVAILABLE", null, null);
	private static final Pattern REQUEST = Pattern.compile(
			"OUTSOURCE-HANDOVER:[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

	private final WmsSpecialAccess access;
	private final WmsSpecialRepository repository;
	private final WmsOutsourceMoveStore store;
	private final WmsOutsourceInspectionService inspection;
	private final RemoteMesOutsourceAuthority authority;
	private final WmsLiveStockMapper stocks;
	private final WmsMaterialReservationService production;
	private final WmsSalesStockReservationService sales;

	/**
	 * @param warehouse 原申请的实际收发仓库
	 * @param orderId 正式原外协申请主键
	 * @param mobile 是否来自实际 PDA 路由
	 * @return 原仓实际隔离回货及当前精确余额，已发完原件仍保留在清单
	 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public List<Eligible> eligible(String warehouse, String orderId, boolean mobile) {
		var scope = warehouseScope(warehouse, false, mobile);
		repository.lockWarehouse(scope);
		order(scope, orderId);
		store.requireReady();
		var sources = store.sources(scope, orderId);
		var stockIds = sources.stream().filter(source -> source.remaining().signum() > 0)
				.map(source -> id(source.receipt().stockId())).collect(Collectors.toSet());
		var byId = stockIds.isEmpty() ? Map.<Long, WmsLiveStockEntity>of() :
				stocks.selectList(stockScope(scope).in(WmsLiveStockEntity::getId, stockIds)).stream()
						.collect(Collectors.toMap(WmsLiveStockEntity::getId, Function.identity()));
		var productionReserved = production.activeReservedNums(stockIds);
		var salesReserved = sales.activeReservedNums(stockIds);
		var progress = eligibleProgress(scope, sources);
		return sources.stream().map(source -> {
			var receipt = source.receipt();
			long stockId = id(receipt.stockId());
			var stock = byId.get(stockId);
			var result = progress.getOrDefault(receipt.flowId(), WAITING);
			boolean intact = source.remaining().signum() == 0
					|| WmsOutsourceMoveContext.matches(source, stock);
			boolean usable = intact && source.remaining().signum() > 0
					&& unreserved(stockId, productionReserved, salesReserved)
					&& (!QUALIFIED.equals(result.status()) || !WmsOutsourceMoveContext.expired(source, stock));
			String available = usable ? number(source.remaining()) : "0";
			return new Eligible(receipt.flowId(), receipt.stockId(), receipt.billNo(), receipt.materialCode(),
					receipt.materialName(), receipt.unit(), receipt.quantity(), available, receipt.batch(),
					receipt.barcode(), intact ? result.status() : UNAVAILABLE.status(), result.taskId(),
					receipt.serialManaged());
		}).toList();
	}

	/**
	 * 实际发往车间。按请求锁、原仓原申请锁、原库存锁的次序核对。
	 * 同一操作人保留原请求重投时返回原过账。
	 *
	 * @param command 仓库的实发数量、选中时原件余额及现场凭证
	 * @param mobile 是否由 PDA 路由核验手机权限
	 * @return 实际出库完成后供车间按原单签收的凭证
	 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public Proof dispatch(Dispatch command, boolean mobile) {
		checkCommand(command);
		var amount = quantity(command.quantity());
		var before = quantity(command.expectedAvailable());
		var scope = warehouseScope(command.warehouseCode(), true, mobile);
		access.requireAction(scope, "execute");
		repository.lockRequest(scope, command.requestId());
		store.requireReady();
		var recorded = store.request(scope, command.requestId());
		if (recorded != null) {
			return replay(scope, command, recorded, amount, before);
		}
		require(repository.operation(scope, command.requestId()) == null, "原号已用于其它仓库作业");
		repository.lockWarehouse(scope);
		repository.lockOutsourceOrder(scope, command.orderId());
		var order = order(scope, command.orderId());
		require(Set.of("APPROVED", "CLOSED").contains(order.state()), "外协原申请当前状态不能实发车间");
		var source = source(scope, order.id(), command.flowId());
		require(source.remaining().compareTo(before) == 0, "原件库存余额已变化，请重新核对");
		var receipt = source.receipt();
		String scan = receipt.barcode().isEmpty() ? receipt.billNo() : receipt.barcode();
		require(scan.equals(command.scannedCode()), "实物码或原入库单号与所选原件不一致");
		var quality = requireQuality(scope, source, QUALIFIED);
		verifyOperation(scope, source);
		var warehouse = access.checkOperation(scope, Direction.OUT, mobile);
		var stock = stock(scope, receipt.stockId(), true);
		verifyStock(source, stock, amount);
		require(!WmsOutsourceMoveContext.expired(source, stock), "合格原件已过期，不能实发车间");
		var staged = store.stage(scope, source, HANDOVER, command.requestId(), id(quality.taskId()), before,
				amount, scan, command.reason(), command.evidence());
		String stamp = handoverStamp(staged);
		var detail = new WmsOutBillDetailEntity();
		BeanUtil.copyProperties(stock, detail, "id");
		detail.setSourceStockId(stock.getId());
		detail.setBillType(BILL_TYPE);
		detail.setMatNum(amount.doubleValue());
		detail.setOperateUnit(stock.getMatUnit());
		detail.setOperateNum(amount.doubleValue());
		detail.setExpansion(stamp);

		var bill = new WmsOutBillEntity();
		bill.setTenantId(scope.tenant());
		bill.setFactoryCode(scope.factory());
		bill.setWarehouseCode(scope.warehouse());
		bill.setWarehouseName(warehouse.getWarehouseName());
		bill.setBillType(BILL_TYPE);
		bill.setDocumentTable(DOCUMENT);
		bill.setDocumentId(staged.id());
		bill.setExpansion(stamp);
		bill.setRemark(command.reason());
		bill.setDetails(List.of(detail));
		if (mobile) {
			bill.setSource(InOutBillSourceEnum.APP.getCode());
		}
		require(Boolean.TRUE.equals(WmsOutsourceMoveContext.execute(bill, Map.of(detail, staged),
						() -> WmsOutBillFactory.getHandler(BILL_TYPE).addAndPass(bill))),
				"委外原件实际出库未完成");
		return finish(scope, staged, bill);
	}

	/**
	 * @param operationId 原 MES 工序任务主键
	 * @return 该工序同厂同原仓实际过账的移动，必须能核对原仓授权
	 */
	public List<Proof> byOperation(String operationId) {
		long operation = id(operationId);
		var actor = access.outsourceMoveReader();
		store.requireReady();
		for (var link : repository.mesOutsourceLinks(actor.tenant(), actor.factory(), operation)) {
			access.requireAction(actor.atWarehouse(link.warehouseCode()), "view");
		}
		var rows = store.byOperation(actor.tenant(), actor.factory(), operation);
		for (String warehouse : rows.stream().map(Proof::warehouseCode).distinct().toList()) {
			access.requireAction(actor.atWarehouse(warehouse), "view");
		}
		return rows;
	}

	/**
	 * @param moveId 已过账的实物移动主键
	 * @return 当前厂及原实际仓授权范围内唯一已出库凭证
	 */
	public Proof proof(String moveId) {
		long movement = id(moveId);
		var actor = access.outsourceMoveReader();
		store.requireReady();
		var posted = store.posted(actor.tenant(), actor.factory(), movement);
		require(posted != null, "当前工厂未找到实际委外移动");
		access.requireAction(actor.atWarehouse(posted.proof().warehouseCode()), "view");
		return posted.proof();
	}

	/**
	 * 原申请退回的受控候选至多一条。第 517 节原件始终由其原库存主键及签发台账确定。
	 *
	 * @param scope 原申请的授权仓库及人员，调用方持有原仓事务锁
	 * @param order 原外协申请
	 * @param flow 已经过原出库或入库账核实的实际原流水
	 * @param barcode 原生库存选择支持的条码、批次或容器检索值，可空串
	 * @param cursor 精确候选不分页，已浏览位置时直接返回空页
	 * @param mobile 移动端原件选择应沿同一仓库手机设置
	 * @return 原件允许退回时的唯一实际库存
	 */
	StockPage returnStock(Scope scope, OrderDocument order, Flow flow, String barcode, String cursor, boolean mobile) {
		WmsSpecialAccess.requireMesOutsourceUser(scope.userId());
		if (mobile) {
			require(access.mobileEnabled(scope), "当前仓库未启用手机作业");
		}
		if (cursor != null) {
			id(cursor);
		}
		store.requireReady();
		if (!"APPROVED".equals(order.state()) || cursor != null) {
			return new StockPage(List.of(), null);
		}
		var source = source(scope, order.id(), flow.id());
		var stock = stock(scope, source.receipt().stockId(), false);
		if (!WmsOutsourceMoveContext.matches(source, stock)
				|| !unreserved(stock.getId())
				|| (!barcode.isEmpty() && !barcode.equals(text(stock.getMatBarcode()))
						&& !barcode.equals(text(stock.getMatBatch())) && !barcode.equals(text(stock.getContainerCode())))
				|| !REJECTED.equals(progress(scope, source).status())) {
			return new StockPage(List.of(), null);
		}
		WmsSerialStockGuard.requireWhole(stock, source.remaining());
		String onHand = number(source.remaining());
		var selected = new StockCandidate(stock.getId().toString(), stock.getMatCode(), stock.getMatName(),
				stock.getMatUnit(), onHand, onHand, stock.getSiteCode(), text(stock.getContainerCode()),
				text(stock.getMatBatch()), text(stock.getMatBarcode()));
		return new StockPage(List.of(selected), null);
	}

	/**
	 * 原生 RETURN 在原仓和所选库存已锁定后预登记原件。
	 * 一次请求中同一保护原流水只可选择一次。
	 *
	 * @param scope 已按原请求核准的实物退回权限及仓库
	 * @param order 原正式外协申请，普通历史继续由原生流程处理
	 * @param command 原生退回命令，保留同版原请求和现场凭证
	 * @param origins 原生流程已核实的原流水
	 * @param stocksByRequestId 按主键顺序锁住的实际所选库存
	 * @return 原实收流水至本事务专用出库授权的对应关系
	 */
	Map<String, Staged> stageReturns(Scope scope, OrderDocument order, Command command,
			Map<String, WmsInoutFlowEntity> origins, Map<String, WmsLiveStockEntity> stocksByRequestId) {
		if (command.action() != Action.RETURN || order.plan().kind() != Kind.OUTSOURCE
				|| origins.values().stream().noneMatch(flow -> OUTSOURCE_OUTPUT.equals(flow.getQualitySourceType()))) {
			return Map.of();
		}
		store.requireReady();
		WmsSpecialAccess.requireMesOutsourceUser(scope.userId());
		var protectedSources = new LinkedHashMap<String, Source>();
		for (var item : command.lines()) {
			var original = origins.get(item.sourceFlowId());
			if (original == null || !OUTSOURCE_OUTPUT.equals(original.getQualitySourceType())) {
				continue;
			}
			require(order.plan().outputs().stream().anyMatch(line -> line.lineId().equals(item.lineId())),
					"受保护原件须按加工品交付原件退回");
			require(!protectedSources.containsKey(item.sourceFlowId()), "同一受检原件每次只能选择一行退回");
			protectedSources.put(item.sourceFlowId(), source(scope, order.id(), item.sourceFlowId()));
		}
		var decided = inspection.protectedProgress(scope,
				protectedSources.values().stream().map(Source::receipt).toList());
		var pending = new HashMap<String, Staged>();
		for (var item : command.lines()) {
			var source = protectedSources.get(item.sourceFlowId());
			if (source == null) {
				continue;
			}
			var quality = decided.getOrDefault(item.sourceFlowId(), WAITING);
			require(REJECTED.equals(quality.status()), "实际原件未签发不合格判定，不能退回供应商");
			var amount = quantity(item.quantity());
			verifyStock(source, stocksByRequestId.get(item.stockId()), amount);
			field(text(item.barcode()), 200, false, "实物码");
			pending.put(item.sourceFlowId(), store.stage(scope, source, RETURN, command.requestId(),
					id(quality.taskId()), source.remaining(), amount, text(item.barcode()), command.reason(),
					command.evidenceReference()));
		}
		return pending;
	}

	/** 原生实物出库、出库流水和保护库存余额须在同一事务均能回读。 */
	Proof finish(Scope scope, Staged staged, WmsOutBillEntity bill) {
		require(bill.getId() != null, "真实出库单主键缺失");
		field(bill.getBillNo(), 100, true, "实际出库单号");
		var proof = store.finish(scope, staged, bill.getId(), bill.getBillNo());
		var receipt = staged.source().receipt();
		var actual = stock(scope, receipt.stockId(), false);
		var remaining = staged.before().subtract(staged.quantity());
		if (remaining.signum() == 0) {
			require(actual == null, "委外原件余额未按本次出库结清");
		}
		else {
			var after = source(scope, receipt.orderId(), receipt.flowId());
			require(after.remaining().compareTo(remaining) == 0 && WmsOutsourceMoveContext.matches(after, actual),
					"委外原件余额与实际出库不守恒");
		}
		return proof;
	}

	/**
	 * 新关闭前须等原件检验签发，并完成被判退且仍有原件余额的物理退回。
	 * 已关闭原申请的回读和旧普通申请不进入这道门。
	 */
	void requireClosable(Scope scope, OrderDocument order, List<Flow> flows) {
		if (flows.stream().noneMatch(flow -> OUTSOURCE_OUTPUT.equals(flow.identity().get("qualitySourceType")))) {
			return;
		}
		WmsSpecialAccess.requireMesOutsourceUser(scope.userId());
		store.requireReady();
		var sources = store.sources(scope, order.id());
		require(!sources.isEmpty() && sources.stream().allMatch(source -> source.remaining().signum() >= 0),
				"未找到完整的原件关闭依据或原件余额异常");
		var remaining = sources.stream().filter(source -> source.remaining().signum() > 0).toList();
		var decided = inspection.protectedProgress(scope, remaining.stream().map(Source::receipt).toList());
		require(remaining.stream().allMatch(source ->
						QUALIFIED.equals(decided.getOrDefault(source.receipt().flowId(), WAITING).status())),
				"存在待判或已判退且仍在库的委外原件，请先完成质检或原件退回");
	}

	private Scope warehouseScope(String warehouse, boolean write, boolean mobile) {
		var scope = access.scope(warehouse, write);
		WmsSpecialAccess.requireMesOutsourceUser(scope.userId());
		if (mobile) {
			require(access.mobileEnabled(scope), "当前仓库未启用手机作业");
		}
		return scope;
	}

	private OrderDocument order(Scope scope, String orderId) {
		var order = repository.order(scope, orderId);
		require(order != null && order.plan() != null && order.plan().kind() == Kind.OUTSOURCE,
				"当前原仓未找到实际外协申请");
		return order;
	}

	private Source source(Scope scope, String orderId, String flowId) {
		var source = store.source(scope, orderId, flowId);
		require(source != null && source.remaining().signum() >= 0, "实际原仓未找到保护原件或原件余额异常");
		return source;
	}

	private LambdaQueryWrapper<WmsLiveStockEntity> stockScope(Scope scope) {
		return new LambdaQueryWrapper<WmsLiveStockEntity>().eq(WmsLiveStockEntity::getTenantId, scope.tenant())
				.eq(WmsLiveStockEntity::getFactoryCode, scope.factory())
				.eq(WmsLiveStockEntity::getWarehouseCode, scope.warehouse());
	}

	private WmsLiveStockEntity stock(Scope scope, String stockId, boolean lock) {
		var query = stockScope(scope).eq(WmsLiveStockEntity::getId, id(stockId));
		if (lock) {
			query.last("FOR UPDATE");
		}
		return stocks.selectOne(query, false);
	}

	private void verifyStock(Source source, WmsLiveStockEntity stock, BigDecimal amount) {
		require(WmsOutsourceMoveContext.matches(source, stock) && unreserved(stock.getId()),
				"原件已变化，或存在活动预留，请核对实际原仓库存");
		var balance = source.remaining().subtract(amount);
		require(balance.signum() >= 0 && Double.isFinite(balance.doubleValue())
						&& BigDecimal.valueOf(balance.doubleValue()).compareTo(balance) == 0,
				"本次数量超过实物余额或无法按原库存精度扣减");
		WmsSerialStockGuard.requireWhole(stock, amount);
	}

	private boolean unreserved(long stockId) {
		var ids = Set.of(stockId);
		return unreserved(stockId, production.activeReservedNums(ids), sales.activeReservedNums(ids));
	}

	private boolean unreserved(long stockId, Map<Long, BigDecimal> productionReserved,
			Map<Long, BigDecimal> salesReserved) {
		require(productionReserved != null && salesReserved != null, "活动预留无法核对");
		return productionReserved.getOrDefault(stockId, BigDecimal.ZERO).signum() == 0
				&& salesReserved.getOrDefault(stockId, BigDecimal.ZERO).signum() == 0;
	}

	private Map<String, InspectionProgress> eligibleProgress(Scope scope, List<Source> sources) {
		try {
			return inspection.protectedProgress(scope, sources.stream().map(Source::receipt).toList());
		}
		catch (RuntimeException exception) {
			log.warn("委外实物清单未能核定检验进展，工厂={}、仓库={}、异常={}",
					scope.factory(), scope.warehouse(), exception.getClass().getSimpleName());
			return sources.stream().collect(Collectors.toMap(source -> source.receipt().flowId(),
					source -> UNAVAILABLE));
		}
	}

	private InspectionProgress progress(Scope scope, Source source) {
		var receipt = source.receipt();
		return inspection.protectedProgress(scope, List.of(receipt)).getOrDefault(receipt.flowId(), WAITING);
	}

	private InspectionProgress requireQuality(Scope scope, Source source, String status) {
		var result = progress(scope, source);
		require(status.equals(result.status()), "所选原件未取得本次实际出库需要的签发结论");
		return result;
	}

	private void verifyOperation(Scope scope, Source source) {
		var receipt = source.receipt();
		var response = authority.handover(source.mesOperationId(), scope.warehouse());
		var actual = response == null ? null : response.getData();
		require(response != null && response.isOk() && actual != null
						&& receipt.tenantId().equals(actual.tenantId()) && receipt.factoryCode().equals(actual.factoryCode())
						&& source.mesOperationId().equals(actual.operationId()) && source.mesTaskId().equals(actual.taskId())
						&& source.apsOperationId().equals(actual.apsOperationId())
						&& source.operationCode().equals(actual.operationCode()) && source.taskCode().equals(actual.taskCode())
						&& source.routeNodeCode().equals(actual.routeNodeCode())
						&& receipt.materialCode().equals(actual.materialCode())
						&& ("MES-OUTSOURCE:" + source.mesOperationId()).equals(actual.reference())
						&& source.plannedQuantity().compareTo(quantity(actual.quantity())) == 0,
				"MES原委外工序当前无法接回，或原工序与仓库冻结来源不一致");
	}

	private void checkCommand(Dispatch command) {
		require(command != null && command.requestId() != null && REQUEST.matcher(command.requestId()).matches(),
				"请保留原实发请求号");
		id(command.orderId());
		id(command.flowId());
		field(command.scannedCode(), 200, true, "实物码或原收货单号");
		field(command.reason(), 500, true, "实发说明");
		field(command.evidence(), 200, true, "实发凭证");
	}

	private Proof replay(Scope scope, Dispatch command, Posted previous, BigDecimal amount, BigDecimal before) {
		var proof = previous.proof();
		require(proof.tenantId().equals(scope.tenant().toString()) && proof.factoryCode().equals(scope.factory())
						&& proof.warehouseCode().equals(scope.warehouse()) && proof.operator().equals(scope.operator())
						&& proof.orderId().equals(command.orderId()) && proof.flowId().equals(command.flowId())
						&& previous.before().compareTo(before) == 0 && quantity(proof.quantity()).compareTo(amount) == 0
						&& Objects.equals(previous.scannedCode(), command.scannedCode())
						&& Objects.equals(previous.reason(), command.reason())
						&& Objects.equals(previous.evidence(), command.evidence()),
				"原实发请求已登记，重投须由原操作人员使用原件、数量和原凭证");
		return proof;
	}

	private String handoverStamp(Staged staged) {
		// 各值已由精确主键或 UUID 命令协议限制为 JSON 安全文本。
		return """
				{"outsourceMove":{"id":"%s","requestId":"%s","sourceFlowId":"%s"}}"""
				.formatted(Long.toString(staged.id()), staged.requestId(), staged.source().receipt().flowId());
	}
}
