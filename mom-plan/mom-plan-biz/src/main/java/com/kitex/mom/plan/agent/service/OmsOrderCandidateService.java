package com.kitex.mom.plan.agent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.oms.entity.OmsOrderBaseTrackEntity;
import com.kitex.mom.oms.entity.OmsOrderDetailsEntity;
import com.kitex.mom.oms.enums.OrderStateEnum;
import com.kitex.mom.plan.agent.mapper.OmsProductionScopeOwnershipMapper;
import com.kitex.mom.plan.mapper.OmsOrderBaseTrackMapper;
import com.kitex.mom.plan.service.OmsOrderDetailsService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 交付调查的销售订单选单，按原跟踪单分页并复用交付取证的所有权门禁。 */
@Service
@RequiredArgsConstructor
public class OmsOrderCandidateService {

	private final PlanAgentActualScopeAccess actualScope;
	private final OmsOrderBaseTrackMapper tracks;
	private final OmsProductionScopeOwnershipMapper ownership;
	private final OmsOrderDetailsService details;

	/** 同一快照内查询订单主表、重号与交付行资格。分页不会按产品行重复返回同一张订单。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public CandidatePage list(Query command) {
		actualScope.require(command.factoryCode(), "read");
		Long tenant = TenantContextHolder.getTenantId();
		String factory = command.factoryCode();
		String keyword = command.keyword() == null ? "" : command.keyword().strip();
		if (tenant == null || tenant <= 0 || keyword.codePoints().anyMatch(Character::isISOControl)
				|| (command.current() - 1L) * command.size() > 1_000_000) {
			throw new CheckedException("销售订单候选查询范围无效");
		}
		var query = orderScope(tenant, factory)
				.select(OmsOrderBaseTrackEntity::getId, OmsOrderBaseTrackEntity::getOrderCode,
						OmsOrderBaseTrackEntity::getCustomerName, OmsOrderBaseTrackEntity::getCustomerCode,
						OmsOrderBaseTrackEntity::getOrderState)
				.orderByDesc(OmsOrderBaseTrackEntity::getId);
		if (!keyword.isEmpty()) {
			query.and(match -> match.like(OmsOrderBaseTrackEntity::getOrderCode, keyword)
					.or().like(OmsOrderBaseTrackEntity::getCustomerName, keyword)
					.or().like(OmsOrderBaseTrackEntity::getCustomerCode, keyword));
		}
		Page<OmsOrderBaseTrackEntity> page = tracks.selectPage(new Page<>(command.current(), command.size()), query);
		Map<String, String> blocked = new LinkedHashMap<>();
		List<Candidate> records = page.getRecords().stream().map(row -> {
			if (row.getId() == null || row.getId() <= 0) {
				throw new CheckedException("销售订单候选主键缺失");
			}
			String code = row.getOrderCode();
			if (!blocked.containsKey(code)) {
				blocked.put(code, unavailableReason(tenant, factory, code));
			}
			String reason = blocked.get(code);
			return new Candidate(row.getId().toString(), displayText(code), displayText(row.getCustomerName()),
					OrderStateEnum.getNameByCode(row.getOrderState()), displayText(row.getCustomerCode()),
					null, null, reason == null, reason);
		}).toList();
		return new CandidatePage(tenant.toString(), factory, "OMS_SALES_ORDER", command.current(), command.size(),
				Long.toString(page.getTotal()), records);
	}

	private LambdaQueryWrapper<OmsOrderBaseTrackEntity> orderScope(Long tenant, String factory) {
		return new LambdaQueryWrapper<OmsOrderBaseTrackEntity>()
				.eq(OmsOrderBaseTrackEntity::getTenantId, tenant)
				.eq(OmsOrderBaseTrackEntity::getFactoryCode, factory)
				.eq(OmsOrderBaseTrackEntity::getDelFlag, "0");
	}

	private String unavailableReason(Long tenant, String factory, String code) {
		if (code == null || !code.matches("[A-Za-z0-9][A-Za-z0-9._/-]{1,99}")) {
			return "销售订单号缺失或格式不可用";
		}
		if (tracks.selectCount(orderScope(tenant, factory).eq(OmsOrderBaseTrackEntity::getOrderCode, code)) != 1L
				|| ownership.countSafeOwner(tenant, factory, code) != 1L) {
			return "订单原号重号或归属待核对";
		}
		// 旧交付行没有租户列。先确认同厂订单号唯一归属，再查看该订单是否有交付行。
		if (!details.exists(new LambdaQueryWrapper<OmsOrderDetailsEntity>()
				.eq(OmsOrderDetailsEntity::getFactoryCode, factory)
				.eq(OmsOrderDetailsEntity::getOrderCode, code))) {
			return "该订单尚无交付行";
		}
		return null;
	}

	private String displayText(String value) {
		return value != null && value.length() <= 500 && value.codePoints().noneMatch(Character::isISOControl) ? value : null;
	}

	/**
	 * 订单跟踪选单查询。
	 * @param factoryCode 当前实名请求的工厂编码
	 * @param keyword 订单号、客户编码或名称中的关键词，可为空
	 * @param current 从 1 开始的页码
	 * @param size 每页最多返回的订单数
	 */
	public record Query(@NotBlank @Size(max = 100) String factoryCode, @Size(max = 100) String keyword,
			@Min(1) @Max(100_000) int current, @Min(1) @Max(50) int size) {
	}

	/**
	 * 订单跟踪选单的分页回执。
	 * @param tenantId 当前实名租户主键的十进制文本
	 * @param factoryCode 已核验的订单所属工厂编码
	 * @param businessType 候选类型，固定为 OMS_SALES_ORDER
	 * @param current 本次查询页码，从 1 开始
	 * @param size 本次每页最多返回的订单数
	 * @param total 同一快照内匹配的订单总数，以十进制文本保留完整精度
	 * @param records 当页订单按跟踪主键倒序返回
	 */
	@JsonInclude(JsonInclude.Include.ALWAYS)
	public record CandidatePage(String tenantId, String factoryCode, String businessType, int current, int size,
			String total, List<Candidate> records) {
	}

	/**
	 * 一条原订单跟踪记录及其交付调查资格。
	 * @param id 原订单跟踪主键的十进制文本
	 * @param businessNo 原销售订单号，缺失或无法展示时为空
	 * @param label 客户名称，未维护时为空
	 * @param status 订单业务状态名称，未知时为空
	 * @param description 客户编码，未维护时为空
	 * @param plannedStart 工单选单共用字段，销售订单固定为空
	 * @param plannedEnd 工单选单共用字段，销售订单固定为空
	 * @param selectable 订单原号归属唯一且已有交付行时为 true
	 * @param unavailableReason 不可选时的业务原因，可选时为空
	 */
	@JsonInclude(JsonInclude.Include.ALWAYS)
	public record Candidate(String id, String businessNo, String label, String status, String description,
			String plannedStart, String plannedEnd, boolean selectable, String unavailableReason) {
	}
}
