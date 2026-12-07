package com.kitex.mom.wms.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.component.PermissionService;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.wms.dto.WmsStockRelabelDTO.Command;
import com.kitex.mom.wms.dto.WmsStockRelabelDTO.Context;
import com.kitex.mom.wms.dto.WmsStockRelabelDTO.Preview;
import com.kitex.mom.wms.dto.WmsStockRelabelDTO.Receipt;
import com.kitex.mom.wms.dto.WmsStockRelabelDTO.ReversalCommand;
import com.kitex.mom.wms.dto.WmsStockRelabelDTO.ReversalPreview;
import com.kitex.mom.wms.dto.WmsStockRelabelDTO.ReversalReceipt;
import com.kitex.mom.wms.enums.menu.LiveStockMenuTypeEnum;
import com.kitex.mom.wms.mapper.WmsStockRelabelMapper;
import com.kitex.mom.wms.service.impl.WmsLiveStockReadAccess;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;

/** 按本仓库存权限读取换码事实，换码和撤销分别授权并由正式库存事务核验。 */
@Service
@RequiredArgsConstructor
public class WmsStockRelabelService {

	/** 库存明细菜单同步时生成本仓的撤销换码按钮。 */
	public static final String REVERSE_PERMISSION = "wms_stockRelabel_reverse";

	private static final String EXECUTE_PERMISSION = "wms_stockRelabel_execute";
	private static final String REQUEST_ID_PATTERN = "[A-Za-z0-9_-]{16,100}";
	private static final int BARCODE_LIMIT = 200;
	private static final int HISTORY_LIMIT = 100;

	private final WmsStockRelabelMapper mapper;
	private final WmsMobileWarehouseAccess factoryAccess;
	private final WmsLiveStockReadAccess stockAccess;
	private final PermissionService permissions;
	private final ObjectMapper json;

	/**
	 * 读取本机原号恢复所需的可信组织和操作者。旧库及只读账号仍可核对身份。
	 *
	 * @param warehouse 用户选择且实际获授权查看库存明细的仓库
	 * @return 当前实名作用域以及正式换码是否可提交
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Context context(String warehouse) {
		var scope = scope(warehouse, false);
		boolean reversalReady = reversalReady();
		boolean execute = ready() && canExecute(warehouse);
		boolean reverse = reversalReady && canReverse(warehouse);
		boolean factoryWrite = (execute || reverse) && hasFactoryWriteAccess();
		return new Context(scope.tenant().toString(), scope.factory(), scope.warehouse(),
				factoryWrite && execute, scope.actorId().toString(), scope.actorAccount(), reversalReady,
				factoryWrite && reverse);
	}

	/** 读取已选库存的实物原码及当前换码条件。未部署时返回空。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Preview preview(String warehouse, Long stockId) {
		var scope = scope(warehouse, false);
		require(stockId != null && stockId > 0, "请选择实际库存行");
		if (!ready()) {
			return null;
		}
		var result = decode(mapper.preview(scope.tenant(), scope.factory(), warehouse, stockId), Preview.class);
		require(result != null && inScope(scope, result.tenantId(), result.factoryCode(), result.warehouseCode())
				&& stockId.toString().equals(result.stockId()) && result.eligible() != null,
				"当前仓库未核到所选库存行");
		return result.withCanExecute(canExecuteInFactory(warehouse));
	}

	/**
	 * 新增或回读同一换码命令。数据库在写事务内核实际物料、旧码、新码及下游占用。
	 *
	 * @param command 所选库存、实扫旧码、新码、原因和稳定请求原号
	 * @return 原号的永久正式回执。返回的身份或原文不一致时，拒绝提交业务事务
	 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public Receipt apply(Command command) {
		require(command != null, "请填写完整的换码内容");
		var scope = scope(command.warehouseCode(), true);
		require(canExecute(scope.warehouse()), "当前账号没有该仓库的单件换码权限");
		Long stockId = originalStockId(command.stockId());
		String oldBarcode = barcode(command.oldBarcode(), "请扫描所选库存的原条码");
		String newBarcode = barcode(command.newBarcode(), "请输入长度 1 至 200 的新条码");
		require(!oldBarcode.equals(newBarcode), "新条码须与原条码不同");
		String reason = requiredText(command.reason(), 300, "请填写长度 1 至 300 的换码原因");
		String request = requestId(command.requestId());
		require(ready(), "当前环境尚未启用单件换码或库存保护不可用");
		String raw = mapper.apply(scope.tenant(), scope.factory(), scope.warehouse(), stockId, oldBarcode, newBarcode,
				reason, request, scope.actorId(), scope.actorAccount(), IdWorker.getId(), IdWorker.getId());
		var receipt = decode(raw, Receipt.class);
		checkReceipt(scope, receipt);
		require(request.equals(receipt.requestId()) && stockId.toString().equals(receipt.sourceStockId())
				&& oldBarcode.equals(receipt.oldBarcode()) && newBarcode.equals(receipt.newBarcode())
				&& reason.equals(receipt.reason()) && scope.actorId().toString().equals(receipt.actorId()),
				"换码回执与本次原号、实物或执行人不一致");
		return receipt;
	}

	/** 按原号读取已确认的回执。该仓未登记该原号或旧库未安装时为空。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Receipt read(String warehouse, String request) {
		var scope = scope(warehouse, false);
		requestId(request);
		if (!ready()) {
			return null;
		}
		var result = decode(mapper.read(scope.tenant(), scope.factory(), warehouse, request), Receipt.class);
		if (result != null) {
			checkReceipt(scope, result);
			require(request.equals(result.requestId()), "换码回执与所查原号不一致");
		}
		return result;
	}

	/** 按一个明确的库存行或原始条码查询本仓最近的换码凭证。未部署时返回空。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public List<Receipt> history(String warehouse, Long stockId, String barcode) {
		var scope = scope(warehouse, false);
		require((stockId != null) != (barcode != null) && (stockId == null || stockId > 0),
				"请选择一条实际库存，或输入一个完整历史条码");
		String code = barcode == null ? null : barcode(barcode, "请输入长度 1 至 200 的历史条码");
		if (!ready()) {
			return null;
		}
		var rows = decode(mapper.history(scope.tenant(), scope.factory(), warehouse, stockId, code), Receipt[].class);
		require(rows != null && rows.length <= HISTORY_LIMIT, "换码履历未能核对");
		var ids = new HashSet<String>();
		for (Receipt row : rows) {
			checkReceipt(scope, row);
			boolean matches = stockId == null
					? code.equals(row.oldBarcode()) || code.equals(row.newBarcode())
					: stockId.toString().equals(row.sourceStockId()) || stockId.toString().equals(row.targetStockId());
			require(matches && ids.add(row.id()), "换码履历与所查库存或条码不一致");
		}
		return List.of(rows);
	}

	/** 按在库实物找下一笔可撤销的原事件。查不到原件或旧库未部署时返回空。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public ReversalPreview reversalCandidate(String warehouse, String stockId) {
		var scope = scope(warehouse, false);
		Long stock = originalStockId(stockId);
		if (!reversalReady()) {
			return null;
		}
		String raw = mapper.reversalCandidate(scope.tenant(), scope.factory(), warehouse, stock);
		var result = checkReversalPreview(scope, raw);
		if (result != null && result.currentStockId() != null) {
			require(stockId.equals(result.currentStockId()), "撤销候选与所选在库实物不一致");
		}
		return result;
	}

	/** 按正式换码凭证预览复位条件。后续事件未处理时，返回按实际原件计算的阻断原因。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public ReversalPreview reversalPreview(String warehouse, String originalRelabelId) {
		var scope = scope(warehouse, false);
		Long original = parseId(originalRelabelId, "请选择完整的原换码凭证");
		if (!reversalReady()) {
			return null;
		}
		String raw = mapper.reversalPreview(scope.tenant(), scope.factory(), warehouse, original);
		var result = checkReversalPreview(scope, raw);
		if (result != null) {
			require(originalRelabelId.equals(result.originalRelabelId()), "撤销预览与所选原换码凭证不一致");
		}
		return result;
	}

	/**
	 * 以两次实扫码恢复原条码。数据库按原人、原文恢复同号，并锁内确认现库存仍为同一件。
	 *
	 * @param command 原换码凭证、预览时的实物库存、实扫当前和恢复条码及原请求号
	 * @return 独立撤销回执，原换码凭证仍永久保留
	 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public ReversalReceipt reversalApply(ReversalCommand command) {
		require(command != null, "请填写完整的撤销换码信息");
		var scope = scope(command.warehouseCode(), true);
		require(canReverse(scope.warehouse()), "当前账号没有该仓库的撤销换码权限");
		Long original = parseId(command.originalRelabelId(), "请选择完整的原换码凭证");
		Long stock = originalStockId(command.expectedStockId());
		String current = barcode(command.currentBarcode(), "请扫描在库实物的当前条码");
		String restore = barcode(command.restoreBarcode(), "请扫描拟恢复的原条码");
		require(!current.equals(restore), "当前条码和恢复条码须不同");
		String reason = requiredText(command.reason(), 300, "请填写长度 1 至 300 的撤销换码原因");
		String request = requestId(command.requestId());
		require(mapper.reversalInstalled(), "当前环境尚未启用撤销换码");
		String raw = mapper.reversalApply(scope.tenant(), scope.factory(), scope.warehouse(), original, stock, current,
				restore, reason, request, scope.actorId(), scope.actorAccount(), IdWorker.getId(), IdWorker.getId());
		var receipt = decode(raw, ReversalReceipt.class);
		checkReversalReceipt(scope, receipt);
		require(request.equals(receipt.requestId()) && original.toString().equals(receipt.originalRelabelId())
				&& stock.toString().equals(receipt.currentStockId()) && current.equals(receipt.currentBarcode())
				&& restore.equals(receipt.restoreBarcode()) && reason.equals(receipt.reason())
				&& scope.actorId().toString().equals(receipt.actorId()),
				"撤销换码回执与本次原号、实物或操作人不一致");
		return receipt;
	}

	/** 按确切撤销请求号或原换码主键查本仓已登记的永久回执，二者只能填写一个。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public ReversalReceipt reversalRead(String warehouse, String request, String originalRelabelId) {
		var scope = scope(warehouse, false);
		require((request != null) != (originalRelabelId != null), "请提供确切的撤销原号或原换码凭证");
		Long original = originalRelabelId == null ? null : parseId(originalRelabelId, "请选择完整的原换码凭证");
		if (request != null) {
			requestId(request);
		}
		if (!mapper.reversalInstalled()) {
			return null;
		}
		String raw = mapper.reversalRead(scope.tenant(), scope.factory(), warehouse, request, original);
		var receipt = decode(raw, ReversalReceipt.class);
		if (receipt != null) {
			checkReversalReceipt(scope, receipt);
			boolean matches = request == null ? originalRelabelId.equals(receipt.originalRelabelId())
					: request.equals(receipt.requestId());
			require(matches, "撤销换码回执与所查原号或原凭证不一致");
		}
		return receipt;
	}

	/** 原仓取自已验证的选择，真实租户、工厂和操作者统一使用认证上下文。 */
	private Scope scope(String warehouse, boolean write) {
		requiredText(warehouse, 100, "请选择实际库存仓库");
		require(!warehouse.contains("*") && !warehouse.contains("?"), "请选择实际库存仓库");
		factoryAccess.requireFactory(write);
		stockAccess.requireView(LiveStockMenuTypeEnum.STOCK_DETAIL, warehouse);
		var actor = SecurityUtils.getUser();
		String account = requiredText(actor.getUsername(), 100, "当前账号无法核对");
		return new Scope(TenantContextHolder.getTenantId(), FactoryContextHolder.getFactoryCode(), warehouse,
				actor.getId(), account);
	}

	private boolean canExecute(String warehouse) {
		return permissions.hasPermission(EXECUTE_PERMISSION, EXECUTE_PERMISSION + "_" + warehouse);
	}

	private boolean canReverse(String warehouse) {
		return permissions.hasPermission(REVERSE_PERMISSION + "_" + warehouse);
	}

	/** 查看仍受读权限控制；工厂作业权限未获确认时，前端仅提供回执查询。 */
	private boolean canExecuteInFactory(String warehouse) {
		return canExecute(warehouse) && hasFactoryWriteAccess();
	}

	private boolean hasFactoryWriteAccess() {
		try {
			factoryAccess.requireFactory(true);
			return true;
		} catch (CheckedException exception) {
			return false;
		}
	}

	private boolean ready() {
		return mapper.installed() && mapper.ready();
	}

	private boolean reversalReady() {
		return mapper.reversalInstalled() && mapper.reversalReady();
	}

	private boolean inScope(Scope scope, String tenant, String factory, String warehouse) {
		return scope.tenant().toString().equals(tenant) && scope.factory().equals(factory) && scope.warehouse().equals(warehouse);
	}

	/** 同号凭证始终关联实际已授权仓和两条不同的库存行，并保留整件数量。 */
	private void checkReceipt(Scope scope, Receipt receipt) {
		require(receipt != null && inScope(scope, receipt.tenantId(), receipt.factoryCode(), receipt.warehouseCode())
				&& idText(receipt.id()) && idText(receipt.sourceStockId()) && idText(receipt.targetStockId())
				&& !receipt.sourceStockId().equals(receipt.targetStockId()) && idText(receipt.actorId())
				&& receipt.requestId() != null && receipt.requestId().matches(REQUEST_ID_PATTERN)
				&& receipt.oldBarcode() != null && receipt.newBarcode() != null
				&& !receipt.oldBarcode().equals(receipt.newBarcode()) && receipt.quantity() != null
				&& receipt.quantity().matches("1(?:\\.0+)?") && receipt.unit() != null && !receipt.unit().isBlank()
				&& receipt.appliedAt() != null, "正式换码回执不完整或超出当前仓库范围");
	}

	/** 旧记录可返回阻断原因。可操作预览必须能核到当前实物、复位条码和整件数量。 */
	private ReversalPreview checkReversalPreview(Scope scope, String raw) {
		var view = decode(raw, ReversalPreview.class);
		if (view == null) {
			return null;
		}
		require(scope.warehouse().equals(view.warehouseCode()) && idText(view.originalRelabelId())
				&& view.eligible() != null, "撤销换码预览超出当前仓库或缺少原凭证");
		if (view.eligible()) {
			require(idText(view.currentStockId()) && validReversalFacts(view.currentBarcode(), view.restoreBarcode(),
					view.siteCode(), view.materialCode(), view.unit(), view.quantity()), "无法核对同件库存及原恢复条码");
		}
		return view.withCanReverse(canReverse(scope.warehouse()) && hasFactoryWriteAccess());
	}

	/** 正式登记必须回读实际仓的不同库存行和稳定操作人，并以原库存单位交接整件。 */
	private void checkReversalReceipt(Scope scope, ReversalReceipt receipt) {
		require(receipt != null && scope.warehouse().equals(receipt.warehouseCode()) && idText(receipt.id())
				&& idText(receipt.originalRelabelId()) && !receipt.id().equals(receipt.originalRelabelId())
				&& idText(receipt.currentStockId()) && idText(receipt.targetStockId())
				&& !receipt.currentStockId().equals(receipt.targetStockId()) && idText(receipt.actorId())
				&& hasText(receipt.actorAccount()) && hasText(receipt.reason()) && hasText(receipt.appliedAt())
				&& receipt.requestId() != null && receipt.requestId().matches(REQUEST_ID_PATTERN)
				&& validReversalFacts(receipt.currentBarcode(), receipt.restoreBarcode(), receipt.siteCode(),
						receipt.materialCode(), receipt.unit(), receipt.quantity()), "撤销换码回执不完整或超出当前仓库");
	}

	private boolean validReversalFacts(String current, String restore, String site, String material, String unit,
			String quantity) {
		return hasText(current) && hasText(restore) && !current.equals(restore) && hasText(site) && hasText(material)
				&& hasText(unit) && quantity != null && quantity.matches("1(?:\\.0+)?");
	}

	private Long originalStockId(String value) {
		return parseId(value, "请选择有效的实际库存行");
	}

	private Long parseId(String value, String message) {
		require(idText(value), message);
		try {
			return Long.valueOf(value);
		} catch (NumberFormatException exception) {
			throw new CheckedException(message, exception);
		}
	}

	private boolean idText(String value) {
		return value != null && value.matches("[1-9][0-9]{0,18}");
	}

	private String requestId(String value) {
		require(value != null && value.matches(REQUEST_ID_PATTERN), "请使用完整的换码请求原号");
		return value;
	}

	private String barcode(String value, String message) {
		return requiredText(value, BARCODE_LIMIT, message);
	}

	private String requiredText(String value, int max, String message) {
		require(value != null && !value.isBlank() && value.equals(value.strip())
				&& value.codePointCount(0, value.length()) <= max && value.codePoints().noneMatch(Character::isISOControl), message);
		return value;
	}

	private boolean hasText(String value) {
		return value != null && !value.isBlank();
	}

	private <T> T decode(String raw, Class<T> type) {
		if (raw == null) {
			return null;
		}
		try {
			return json.readValue(raw, type);
		} catch (JsonProcessingException exception) {
			throw new CheckedException("换码正式凭证格式无法核对", exception);
		}
	}

	private void require(boolean condition, String message) {
		if (!condition) {
			throw new CheckedException(message);
		}
	}

	/** 实际组织、仓库及实名操作者。 */
	private record Scope(Long tenant, String factory, String warehouse, Long actorId, String actorAccount) {
	}
}
