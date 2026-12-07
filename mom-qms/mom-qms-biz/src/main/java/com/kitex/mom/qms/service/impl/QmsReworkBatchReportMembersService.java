package com.kitex.mom.qms.service.impl;

import static com.kitex.mom.qms.service.impl.QmsInspectionHistorySupport.require;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.qms.dto.QmsReworkBatchReportMembersDTO.Availability;
import com.kitex.mom.qms.dto.QmsReworkBatchReportMembersDTO.CaptureBasis;
import com.kitex.mom.qms.dto.QmsReworkBatchReportMembersDTO.View;
import com.kitex.mom.qms.mapper.QmsReworkBatchReportMembersMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** 批返工的完工报工成员回读，按原完工和同一授权组织显示原件。 */
@Service
@RequiredArgsConstructor
public class QmsReworkBatchReportMembersService {

	private static final String ABSENT = "原批返工完工原件尚未形成或不适用";
	private static final String INVALID = "批返工完工原件的身份、数量或分页待核";
	private static final int MAX_PAGE_SIZE = 100;
	private static final String MAX_ID = Long.toString(Long.MAX_VALUE);
	private static final Pattern ID = Pattern.compile("[1-9][0-9]{0,18}");
	private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");
	private static final Pattern QUANTITY = Pattern.compile("[0-9]+(?:\\.[0-9]+)?");
	private static final Set<String> FROZEN_MODES = Set.of("QUANTITY", "TRANSFER_CARD", "PACKAGE_QUANTITY");

	private final QmsInspectionHistorySupport access;
	private final QmsReworkBatchReportMembersMapper mapper;

	/**
	 * 在一次读快照中优先读取完工冻结成员。原号无冻结证据时沿历史原件回核。
	 * @param taskId 实际返工工单主键
	 * @param requestId 原完工请求号
	 * @param page 当前页码，从 1 起算
	 * @param size 当前页最多返回的成员数
	 * @return 原完工的核实状态和当前成员页
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public View read(Long taskId, String requestId, int page, int size) {
		String factory = access.requireRead();
		Long tenant = TenantContextHolder.getTenantId();
		require(taskId != null && taskId > 0 && text(requestId, 200), "请选择实际返工工单和原完工请求号");
		require(page > 0 && size > 0 && size <= MAX_PAGE_SIZE, "页码须从 1 起算，每页可读 1 至 100 笔原件");
		String raw;
		boolean frozen;
		try {
			Boolean frozenAvailable = mapper.frozenAvailable();
			require(!Boolean.FALSE.equals(frozenAvailable), "当前服务缺少批返工完工冻结原件读取权限");
			raw = Boolean.TRUE.equals(frozenAvailable) ? mapper.readFrozen(tenant, factory, taskId, requestId, page, size) : null;
			frozen = raw != null;
			// 已安装的冻结读取出错须保留失败。只有不存在该原号的冻结记录时才读取历史依据。
			if (!frozen) {
				Boolean available = mapper.available();
				require(!Boolean.FALSE.equals(available), "当前服务缺少批返工完工原件读取权限");
				raw = Boolean.TRUE.equals(available) ? mapper.read(tenant, factory, taskId, requestId, page, size) : null;
			}
		} catch (DataAccessException failure) {
			throw new CheckedException("暂时无法核对原批返工完工原件，请重试", failure);
		}
		if (raw == null) {
			return new View(tenant.toString(), factory, taskId.toString(), requestId, Availability.UNAVAILABLE,
						ABSENT, null, null, null, null, null, null, null, null, null, null, 0, page, size, List.of(), null);
		}
		var source = QmsInspectionBasisJson.read(raw, View.class);
		require(source != null && tenant.toString().equals(source.tenantId()) && factory.equals(source.factoryCode())
					&& taskId.toString().equals(source.taskId()) && requestId.equals(source.requestId())
					&& source.availability() != null && source.total() != null && source.members() != null, INVALID);
		require(frozen ? source.captureBasis() == CaptureBasis.COMPLETION_FROZEN
					&& source.availability() == Availability.VERIFIED : source.captureBasis() == null, INVALID);
		verify(source, page, size, frozen);
		CaptureBasis basis = source.captureBasis();
		if (!frozen && source.availability() == Availability.VERIFIED) {
			basis = CaptureBasis.HISTORICAL_WITNESSES;
		}
		return new View(source.tenantId(), source.factoryCode(), source.taskId(), source.requestId(), source.availability(),
					source.issue(), source.outboxId(), source.completionEventId(), source.happenedAt(), source.workOrderCode(),
					source.operationCode(), source.materialCode(), source.sourceInspectionTaskId(), source.unit(), source.quantity(),
					source.membershipHash(), source.total(), page, size, List.copyOf(source.members()), basis);
	}

	/** 待核时留存原因，只有可核全量原件才接受成员和原量。 */
	private void verify(View source, int page, int size, boolean frozen) {
		if (source.availability() == Availability.PENDING) {
			require(text(source.issue(), 1000) && source.total() == 0 && source.members().isEmpty()
						&& source.unit() == null && source.quantity() == null && source.membershipHash() == null, INVALID);
			return;
		}
		long remaining = source.total() - ((long) page - 1) * size;
		require(source.availability() == Availability.VERIFIED && source.issue() == null && source.total() > 0
					&& source.members().size() == Math.max(0, Math.min(size, remaining))
					&& id(source.outboxId()) && id(source.completionEventId()) && id(source.sourceInspectionTaskId())
					&& text(source.workOrderCode(), 200) && text(source.operationCode(), 200) && text(source.materialCode(), 200)
					&& text(source.unit(), 100) && source.membershipHash() != null && HASH.matcher(source.membershipHash()).matches(), INVALID);
		LocalDateTime completed = time(source.happenedAt());
		BigDecimal completedQuantity = quantity(source.quantity());
		BigDecimal pageQuantity = BigDecimal.ZERO;
		var reports = new HashSet<String>();
		var births = new HashSet<String>();
		var stocks = new HashSet<String>();
		var flows = new HashSet<String>();
		for (var member : source.members()) {
			require(member != null && id(member.reportId()) && reports.add(member.reportId())
						&& id(member.birthId()) && births.add(member.birthId())
						&& text(member.arrangeCode(), 200) && text(member.requestId(), 200)
						&& !time(member.acceptedAt()).isAfter(completed), INVALID);
			if (frozen) {
				require(member.reportMode() != null && FROZEN_MODES.contains(member.reportMode())
							&& id(member.stockId()) && stocks.add(member.stockId())
							&& id(member.flowId()) && flows.add(member.flowId()), INVALID);
			} else {
				require(member.reportMode() == null && member.stockId() == null && member.flowId() == null, INVALID);
			}
			pageQuantity = pageQuantity.add(quantity(member.quantity()));
		}
		require(source.members().size() == source.total() ? pageQuantity.compareTo(completedQuantity) == 0
					: pageQuantity.compareTo(completedQuantity) < 0, INVALID);
	}

	private boolean text(String value, int maximum) {
		return value != null && !value.isBlank() && value.length() <= maximum && value.equals(value.strip())
					&& value.chars().noneMatch(Character::isISOControl);
	}

	private boolean id(String value) {
		return value != null && ID.matcher(value).matches()
					&& (value.length() < MAX_ID.length() || value.compareTo(MAX_ID) <= 0);
	}

	private LocalDateTime time(String value) {
		require(text(value, 29), INVALID);
		try {
			return LocalDateTime.parse(value);
		} catch (DateTimeParseException failure) {
			throw new CheckedException(INVALID, failure);
		}
	}

	private BigDecimal quantity(String value) {
		require(value != null && value.length() <= 100 && QUANTITY.matcher(value).matches(), INVALID);
		var result = new BigDecimal(value);
		require(result.signum() > 0, INVALID);
		return result;
	}
}
