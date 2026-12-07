package com.kitex.mom.wms.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.wms.dto.WmsSiteMoveReversalDTO.Command;
import com.kitex.mom.wms.dto.WmsSiteMoveReversalDTO.Context;
import com.kitex.mom.wms.dto.WmsSiteMoveReversalDTO.Preview;
import com.kitex.mom.wms.dto.WmsSiteMoveReversalDTO.Receipt;
import com.kitex.mom.wms.enums.menu.MenuCommonBizTypeEnum;
import com.kitex.mom.wms.mapper.WmsSiteMoveReversalMapper;
import com.kitex.mom.wms.service.impl.WmsMaterialMoveSiteAccess;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.regex.Pattern;

/** 按原移库和实际仓级岗位办理同一实物的受控复位，永久回执用于原号查账及重试。 */
@Service
@RequiredArgsConstructor
public class WmsSiteMoveReversalService {

	private static final String MOVE_SITE = MenuCommonBizTypeEnum.MOVE_SITE.getCode();
	private static final Pattern REQUEST_PATTERN = Pattern.compile("[A-Za-z0-9_-]{16,100}");
	private static final Pattern ID_PATTERN = Pattern.compile("[1-9][0-9]{0,18}");

	private final WmsSiteMoveReversalMapper mapper;
	private final WmsMobileWarehouseAccess factoryAccess;
	private final WmsMaterialMoveSiteAccess moveAccess;
	private final WmsWarehouseBusinessGuard warehouseGuard;
	private final ObjectMapper json;

	/** 返回可见仓及当前实名身份。功能未部署时仍能核对登录身份，写入权限标记为不可用。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Context context(String warehouse) {
		var scope = scope(warehouse, false);
		return new Context(scope.tenant().toString(), scope.factory(), scope.warehouse(), ready() && canExecute(scope),
				scope.actorId().toString(), scope.actor());
	}

	/** 读取确切原单与当前可复位库存。无匹配原单、旧库未部署或功能保护不齐时返回空。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Preview preview(String warehouse, String originalMoveId) {
		var scope = scope(warehouse, false);
		Long original = parseId(originalMoveId, "请选择实际的原移库记录");
		if (!ready()) {
			return null;
		}
		var view = decode(mapper.preview(scope.tenant(), scope.factory(), scope.warehouse(), original), Preview.class);
		if (view == null) {
			return null;
		}
		require(warehouse.equals(view.warehouseCode()) && originalMoveId.equals(view.originalMoveId())
				&& view.eligible() != null, "预览与所选原仓或原移库记录不一致");
		String configurationReason = null;
		if (view.eligible()) {
			require(idText(view.currentStockId()) && hasPlacementChange(view.sourceSiteCode(), view.targetSiteCode(),
					view.containerCode(), view.targetContainerCode())
					&& hasText(view.materialCode()) && hasText(view.unit()) && positiveQuantity(view.quantity()),
					"原移库的当前库存、原库位或数量凭证不完整");
			var configuration = warehouseGuard.evaluate(warehouse, MOVE_SITE, false);
			if (!configuration.allowed()) {
				configurationReason = configuration.reason();
			}
		}
		return view.withAccess(canExecute(scope), configurationReason);
	}

	/**
	 * 以当前登录人办理或恢复原反移命令。数据库锁定现存库存并核原人、原文及最新实物证据。
	 *
	 * @param command 本仓所选原移库记录、查询到的当前库存、原号和原因
	 * @return 库存与移动业务同事务登记的正式回执
	 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public Receipt apply(Command command) {
		require(command != null, "请填写完整的反向移库内容");
		var scope = scope(command.warehouseCode(), true);
		require(moveAccess.canReverse(scope.warehouse()), "当前账号没有该仓库的反向移库权限");
		Long original = parseId(command.originalMoveId(), "请选择实际的原移库记录");
		Long current = parseId(command.expectedCurrentStockId(), "请重新核对原单的当前库存");
		String request = requestId(command.requestId());
		String reason = requiredText(command.reason(), 300, "请填写长度 1 至 300 的反向移库原因");
		require(mapper.installed(), "当前环境尚未启用反向移库");
		// 恢复已有原号时仍经权威命令核原文，仓库当前配置只拦新写。
		if (findReceipt(scope, request, null) == null) {
			require(mapper.ready(), "当前库存保护不可用");
			warehouseGuard.check(scope.warehouse(), MOVE_SITE, false);
		}
		var receipt = decode(mapper.apply(scope.tenant(), scope.factory(), scope.warehouse(), original, current,
				request, reason, scope.actorId(), scope.actor(), IdWorker.getId(), IdWorker.getId()), Receipt.class);
		checkReceipt(scope, receipt);
		require(request.equals(receipt.requestId()) && command.originalMoveId().equals(receipt.originalMoveId())
				&& command.expectedCurrentStockId().equals(receipt.currentStockId()) && reason.equals(receipt.reason())
				&& scope.actorId().toString().equals(receipt.actorId()),
				"反向移库回执与本次原件、原请求或操作者不一致");
		return receipt;
	}

	/** 查本仓永久凭证。请求号与记录主键二选一，记录主键可用原移库或反向移库行，未结账时为空。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Receipt read(String warehouse, String request, String originalMoveId) {
		var scope = scope(warehouse, false);
		require((request != null) != (originalMoveId != null), "请提供确切的请求原号或移库记录");
		Long move = originalMoveId == null ? null : parseId(originalMoveId, "请选择实际的移库记录");
		if (request != null) {
			requestId(request);
		}
		return mapper.installed() ? findReceipt(scope, request, move) : null;
	}

	/** 同仓读权限适用于原单和回执，认证工厂与实名操作人取自服务器上下文。 */
	private Scope scope(String warehouse, boolean write) {
		requiredText(warehouse, 100, "请选择实际移库仓库");
		require(!warehouse.contains("*") && !warehouse.contains("?"), "请选择实际移库仓库");
		factoryAccess.requireFactory(write);
		moveAccess.requireView(warehouse);
		var actor = SecurityUtils.getUser();
		return new Scope(TenantContextHolder.getTenantId(), FactoryContextHolder.getFactoryCode(), warehouse, actor.getId(),
				requiredText(actor.getUsername(), 100, "当前操作账号无法核对"));
	}

	/** 工厂写授权失效时保留现有查看与回执核账权限。 */
	private boolean canExecute(Scope scope) {
		if (!moveAccess.canReverse(scope.warehouse())) {
			return false;
		}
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

	/** 仅接受从实际本仓读回并匹配单一查询身份的永久凭证。 */
	private Receipt findReceipt(Scope scope, String request, Long move) {
		var result = decode(mapper.read(scope.tenant(), scope.factory(), scope.warehouse(), request, move), Receipt.class);
		if (result != null) {
			checkReceipt(scope, result);
			String selected = move == null ? null : move.toString();
			boolean matches = selected == null ? request.equals(result.requestId())
					: selected.equals(result.originalMoveId()) || selected.equals(result.reversalMoveId());
			require(matches, "反向移库回执与所查原号或移库记录不一致");
		}
		return result;
	}

	/** 新移动和新库存须有不同于原记录的正式身份，数量及库位按库存单位回读。 */
	private void checkReceipt(Scope scope, Receipt receipt) {
		require(receipt != null && scope.warehouse().equals(receipt.warehouseCode()) && idText(receipt.originalMoveId())
				&& idText(receipt.reversalMoveId()) && !receipt.originalMoveId().equals(receipt.reversalMoveId())
				&& ("R478-" + receipt.reversalMoveId()).equals(receipt.reversalBillNo()) && idText(receipt.currentStockId())
				&& idText(receipt.reversalStockId()) && !receipt.currentStockId().equals(receipt.reversalStockId())
				&& hasPlacementChange(receipt.sourceSiteCode(), receipt.targetSiteCode(), receipt.containerCode(),
						receipt.targetContainerCode()) && hasText(receipt.materialCode())
				&& positiveQuantity(receipt.quantity()) && hasText(receipt.unit()) && hasText(receipt.actor())
				&& idText(receipt.actorId()) && hasText(receipt.reason()) && hasText(receipt.appliedAt())
				&& receipt.requestId() != null && REQUEST_PATTERN.matcher(receipt.requestId()).matches(),
				"正式复位回执不完整或超出当前仓库范围");
	}

	/** 可复位的放置必须改变实际库位或同一库位内的容器，散件容器空值统一比较。 */
	private boolean hasPlacementChange(String sourceSite, String targetSite, String sourceContainer,
			String targetContainer) {
		return hasText(sourceSite) && hasText(targetSite) && (!sourceSite.equals(targetSite)
				|| !Objects.equals(normalizedContainer(sourceContainer), normalizedContainer(targetContainer)));
	}

	private String normalizedContainer(String value) {
		return hasText(value) ? value.strip() : null;
	}

	private boolean positiveQuantity(String value) {
		if (!hasText(value)) {
			return false;
		}
		try {
			return new BigDecimal(value).signum() > 0;
		} catch (NumberFormatException exception) {
			return false;
		}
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
		return value != null && ID_PATTERN.matcher(value).matches();
	}

	private String requestId(String value) {
		require(value != null && REQUEST_PATTERN.matcher(value).matches(), "请使用完整的反向移库请求原号");
		return value;
	}

	private String requiredText(String value, int max, String message) {
		require(hasText(value) && value.equals(value.strip()) && value.codePointCount(0, value.length()) <= max
				&& value.codePoints().noneMatch(Character::isISOControl), message);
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
			throw new CheckedException("反向移库正式凭证格式无法核对", exception);
		}
	}

	private void require(boolean condition, String message) {
		if (!condition) {
			throw new CheckedException(message);
		}
	}

	/** 服务端认证过的原仓组织和实名操作者。 */
	private record Scope(Long tenant, String factory, String warehouse, Long actorId, String actor) {
	}
}
