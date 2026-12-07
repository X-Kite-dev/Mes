package com.kitex.mom.mes.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.type.LogicalType;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.dto.MesBatchReworkOutputStockDTO.Member;
import com.kitex.mom.mes.dto.MesBatchReworkOutputStockDTO.State;
import com.kitex.mom.mes.dto.MesBatchReworkOutputStockDTO.View;
import com.kitex.mom.mes.mapper.MesBatchReworkOutputStockMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** 在授权工厂按批返工冻结原件核对产出库存当前状态。 */
@Service
@RequiredArgsConstructor
public class MesBatchReworkOutputStockService {

	private static final int MAX_PAGE_SIZE = 100;
	private static final int MAX_MEMBERS = 10_000;
	private static final String INVALID = "原批返工结果库存的归属、状态或分页待核";
	private static final String MAX_ID = Long.toString(Long.MAX_VALUE);
	private static final Pattern ID = Pattern.compile("[1-9][0-9]{0,18}");
	private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");
	private static final Pattern QUANTITY = Pattern.compile("[0-9]+(?:\\.[0-9]+)?");
	private static final Set<String> INSPECTION_STATES = Set.of("NOT_REQUIRED", "PENDING", "PARTIAL", "RELEASED", "REJECTED");
	private static final ObjectReader JSON = JsonMapper.builder()
				.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
				.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
				.disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
				.withCoercionConfig(LogicalType.Integer, config -> config.setCoercion(CoercionInputShape.String, CoercionAction.Fail))
				.withCoercionConfig(LogicalType.Textual, config -> config
						.setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
						.setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
						.setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail))
				.build().readerFor(View.class);

	private final MesActualFactoryAccessService factoryAccess;
	private final MesBatchReworkOutputStockMapper mapper;

	/**
	 * 在同一读快照核对原完工及其结果库存，缺少冻结原件或访问条件时拒绝返回当前库存。
	 * @param taskId 本厂实际返工工单主键文本
	 * @param requestId 该工单的原完工请求号
	 * @param page 从 1 起算的页码
	 * @param size 每页最多 100 笔
	 * @return 对应完工的原库存核对页
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public View read(String taskId, String requestId, int page, int size) {
		String factory = factoryAccess.require("read");
		Long tenant = TenantContextHolder.getTenantId();
		require(tenant != null && tenant > 0 && id(taskId) && text(requestId, 200), "请选择实际返工工单和原完工请求号");
		require(page > 0 && size > 0 && size <= MAX_PAGE_SIZE, "页码须从 1 起算，每页可读 1 至 100 笔原件");
		String raw;
		try {
			Boolean available = mapper.available();
			require(available != null, "当前服务尚未开通批返工结果库存查询");
			require(available, "当前服务缺少批返工结果库存读取权限");
			raw = mapper.read(tenant, factory, Long.valueOf(taskId), requestId, page, size);
		} catch (DataAccessException failure) {
			throw new CheckedException("暂时无法核对原批返工结果库存，请重试", failure);
		}
		require(raw != null, "原批返工没有可核的完工冻结库存");
		View view = decode(raw);
		require(view != null && tenant.toString().equals(view.tenantId()) && factory.equals(view.factoryCode())
					&& taskId.equals(view.taskId()) && requestId.equals(view.requestId()) && id(view.outboxId())
					&& view.membershipHash() != null && HASH.matcher(view.membershipHash()).matches(), INVALID);
		verifyPage(view, page, size);
		return view;
	}

	private View decode(String raw) {
		try {
			return JSON.readValue(raw);
		} catch (JsonProcessingException failure) {
			throw new CheckedException(INVALID, failure);
		}
	}

	/** 页内每个成员保持独立的原报工和库存。不同原号或损坏的页不能用当前库存补齐。 */
	private void verifyPage(View view, int page, int size) {
		require(Objects.equals(view.page(), page) && Objects.equals(view.size(), size) && view.total() != null
					&& view.total() > 0 && view.total() <= MAX_MEMBERS && view.members() != null, INVALID);
		long remaining = view.total() - (page - 1L) * size;
		require(view.members().size() == Math.max(0, Math.min(size, remaining)), INVALID);
		OffsetDateTime observed = utc(view.observedAt());
		var reportIds = new HashSet<String>();
		var stockIds = new HashSet<String>();
		for (Member member : view.members()) {
			require(member != null && id(member.reportId()) && reportIds.add(member.reportId())
						&& id(member.stockId()) && stockIds.add(member.stockId()), INVALID);
			verifyMember(member, observed);
		}
	}

	/** 只有本次仍能核实原库存行时才接受其现状。已变化的原库存数量允许为零。 */
	private void verifyMember(Member member, OffsetDateTime observed) {
		require(text(member.unit(), 100) && member.state() != null && member.flags() != null
					&& member.flags().stream().allMatch(Objects::nonNull)
					&& new HashSet<>(member.flags()).size() == member.flags().size(), INVALID);
		BigDecimal frozen = quantity(member.frozenQuantity());
		require(frozen.signum() > 0, INVALID);
		boolean hasCurrentDetails = member.currentQuantity() != null || member.inspectionStatus() != null
					|| member.warehouseCode() != null || member.siteCode() != null
					|| member.physicalLocationCode() != null || member.physicalConfirmedAt() != null;
		if (member.state() == State.MISSING || member.state() == State.UNVERIFIED) {
			require(!hasCurrentDetails, INVALID);
			return;
		}
		if (member.state() == State.CHANGED && !hasCurrentDetails) {
			return;
		}
		BigDecimal current = quantity(member.currentQuantity());
		require(member.inspectionStatus() != null && INSPECTION_STATES.contains(member.inspectionStatus()), INVALID);
		if (member.state() == State.PENDING_ORIGINAL) {
			require("PENDING".equals(member.inspectionStatus()) && frozen.compareTo(current) == 0 && member.flags().isEmpty(), INVALID);
		}
		require((member.warehouseCode() == null || text(member.warehouseCode(), 100))
					&& (member.siteCode() == null || text(member.siteCode(), 100)), INVALID);
		if (member.physicalLocationCode() != null || member.physicalConfirmedAt() != null) {
			require(text(member.physicalLocationCode(), 100) && !utc(member.physicalConfirmedAt()).isAfter(observed), INVALID);
		}
	}

	private boolean id(String value) {
		return value != null && ID.matcher(value).matches() && (value.length() < MAX_ID.length() || value.compareTo(MAX_ID) <= 0);
	}

	private boolean text(String value, int maximum) {
		return value != null && !value.isBlank() && value.length() <= maximum && value.equals(value.strip())
					&& value.chars().noneMatch(Character::isISOControl);
	}

	private BigDecimal quantity(String value) {
		require(value != null && value.length() <= 100 && QUANTITY.matcher(value).matches(), INVALID);
		return new BigDecimal(value);
	}

	private OffsetDateTime utc(String value) {
		require(text(value, 30) && value.endsWith("Z"), INVALID);
		try {
			OffsetDateTime time = OffsetDateTime.parse(value);
			require(ZoneOffset.UTC.equals(time.getOffset()), INVALID);
			return time;
		} catch (DateTimeParseException failure) {
			throw new CheckedException(INVALID, failure);
		}
	}

	private void require(boolean condition, String message) {
		if (!condition) {
			throw new CheckedException(message);
		}
	}
}
