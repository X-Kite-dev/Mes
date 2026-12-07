package com.kitex.mom.mes.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.dto.MesScrapPhysicalReceiptDTO.Command;
import com.kitex.mom.mes.dto.MesScrapPhysicalReceiptDTO.Receipt;
import com.kitex.mom.mes.dto.MesScrapPhysicalReceiptDTO.View;
import com.kitex.mom.mes.mapper.MesScrapAuditEventMapper;
import com.kitex.mom.mes.mapper.MesScrapAuditEventMapper.Entry;
import com.kitex.mom.mes.mapper.MesScrapPhysicalReceiptMapper;
import com.kitex.mom.mes.mapper.MesScrapPhysicalReceiptMapper.Header;
import com.kitex.mom.mes.mapper.MesScrapPhysicalReceiptMapper.Link;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Objects;

/** 制程报废确认单关联已异岗验证的实物执行原件。数量可逐笔核平，库存及计划继续沿原业务账。 */
@Service
@RequiredArgsConstructor
public class MesScrapPhysicalReceiptService {

	private final MesActualFactoryAccessService access;
	private final MesScrapAuditHistoryService history;
	private final MesScrapPhysicalReceiptMapper receipts;
	private final MesScrapAuditEventMapper events;
	private final ObjectMapper json;

	/** 查询当前实际工厂的原单、有效审核量及已核对的实物回执。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public View view(Long id) {
		var scope = scope("read", id, false);
		return view(scope, approval(scope), links(scope));
	}

	/**
	 * 按原执行请求号或精确主键核对同厂、同工单、物料及单位；不创建新库存动作。
	 *
	 * @return 已核实的执行回执和可回看的原凭证
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Receipt preview(Long id, String reference, Integer expectedVersion) {
		var scope = scope("read", id, false);
		var audit = requireApproval(scope, expectedVersion);
		if (reference == null || reference.isBlank() || reference.length() > 100
				|| reference.chars().anyMatch(Character::isISOControl)) {
			throw new CheckedException("请填写完整的实物处置执行号或请求号");
		}
		var candidates = receipts.candidates(scope.tenant(), scope.factory(), reference.strip());
		require(candidates.size() == 1, "当前工厂未找到唯一的实物报废执行原件");
		Long execution = candidates.get(0).id();
		var current = links(scope);
		var existing = existing(current, execution);
		if (existing != null) {
			return stored(existing);
		}
		var proof = receipt(verified(scope, audit, execution));
		requireRoom(audit, current, proof);
		return proof;
	}

	/**
	 * 按原审核轮次与真实执行主键关联。原单锁用于累计量和撤审互斥，执行唯一约束用于跨单防重。
	 *
	 * @return 关联后可重新读取的完整原单凭证范围
	 */
	@Transactional(rollbackFor = Exception.class)
	public View attach(Long id, Command command) {
		require(command != null, "请选择实际报废执行回执");
		Long execution = executionId(command.executionId());
		var scope = scope("write", id, true);
		var audit = requireApproval(scope, command.expectedVersion());
		var current = links(scope);
		if (existing(current, execution) != null) {
			return view(scope, audit, current);
		}
		String raw = verified(scope, audit, execution);
		BigDecimal quantity = requireRoom(audit, current, receipt(raw));
		var actor = SecurityUtils.getUser();
		int saved = receipts.attach(scope.tenant(), scope.factory(), id, audit.id(), execution, quantity, raw,
					actor.getId(), actor.getUsername());
		require(saved == 1, "该实物执行回执已有关联，请核对原单");
		return view(scope, audit, links(scope));
	}

	private Scope scope(String level, Long id, boolean lock) {
		require(id != null && id > 0, "请选择有效的原报废单");
		String factory = access.require(level);
		history.requireInstalled();
		Long tenant = TenantContextHolder.getTenantId();
		Header original = receipts.source(tenant, factory, id, lock);
		require(original != null, "当前工厂未找到原报废单");
		require("制程报废".equals(original.materialType())
					&& ("MANUAL".equals(original.sourceType())
						|| (original.sourceType() == null && original.sourceReference() == null)),
				"请选择手工制程报废单");
		return new Scope(tenant, factory, original);
	}

	private Entry approval(Scope scope) {
		Header original = scope.header();
		if (!"1".equals(original.status()) || original.auditVersion() == null || original.auditVersion() <= 0) {
			return null;
		}
		return events.approved(scope.tenant(), scope.factory(), original.id(), original.auditVersion());
	}

	private Entry requireApproval(Scope scope, Integer version) {
		require(version != null && version > 0 && Objects.equals(version, scope.header().auditVersion()),
				"当前审核轮次已变化，请重新读取报废原单");
		Entry audit = approval(scope);
		require(audit != null, "请先取得本轮正式审核原件");
		require(audit.unit() != null && !audit.unit().isBlank(), "本轮审核缺少原单位，请核对单据");
		return audit;
	}

	private List<Link> links(Scope scope) {
		return receipts.links(scope.tenant(), scope.factory(), scope.header().id());
	}

	private Link existing(List<Link> links, Long execution) {
		return links.stream().filter(link -> execution.equals(link.executionId())).findAny().orElse(null);
	}

	private String verified(Scope scope, Entry audit, Long execution) {
		String raw = receipts.verified(scope.tenant(), scope.factory(), execution, audit.taskId(),
					audit.workOrder(), audit.materialCode(), audit.unit());
		require(raw != null, "未核实同工厂、工单、物料和原单位的实际扣减及异岗验证凭证");
		return raw;
	}

	private BigDecimal requireRoom(Entry audit, List<Link> links, Receipt proof) {
		BigDecimal offered = new BigDecimal(proof.quantity());
		require(covered(links).add(offered).compareTo(audit.quantity()) <= 0, "原执行量超过本轮尚未关联的审核量");
		return offered;
	}

	private View view(Scope scope, Entry audit, List<Link> links) {
		BigDecimal total = covered(links);
		String state = "AUDIT_REQUIRED";
		if (audit != null && audit.unit() != null) {
			state = total.signum() == 0 ? "NONE" : total.compareTo(audit.quantity()) == 0 ? "COMPLETE" : "PARTIAL";
		}
		return new View(scope.tenant().toString(), scope.factory(), scope.header().id().toString(),
					Objects.requireNonNullElse(scope.header().auditVersion(), 0),
					audit == null ? null : decimal(audit.quantity()), decimal(total), audit == null ? null : audit.unit(),
					state, links.stream().map(this::stored).toList());
	}

	private Receipt stored(Link link) {
		Receipt original = receipt(link.proof());
		return new Receipt(original.caseId(), original.executionId(), original.verificationId(), original.reportId(),
					original.orderCode(), original.operationCode(), original.unit(), original.quantity(), original.appliedAt(),
					DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(link.linkedAt()), link.actorAccount());
	}

	private Receipt receipt(String proof) {
		try {
			return json.readValue(proof, Receipt.class);
		} catch (JsonProcessingException invalid) {
			throw new CheckedException("原报废凭证结构待核", invalid);
		}
	}

	private BigDecimal covered(List<Link> links) {
		return links.stream().map(Link::quantity).reduce(BigDecimal.ZERO, BigDecimal::add);
	}

	private Long executionId(String value) {
		if (value == null || !value.matches("[1-9][0-9]{0,18}")) {
			throw new CheckedException("原实物处置执行主键格式不正确");
		}
		try {
			return Long.valueOf(value);
		} catch (NumberFormatException invalid) {
			throw new CheckedException("原实物处置执行主键格式不正确", invalid);
		}
	}

	private static String decimal(BigDecimal number) {
		return number.stripTrailingZeros().toPlainString();
	}

	private static void require(boolean condition, String message) {
		if (!condition) {
			throw new CheckedException(message);
		}
	}

	private record Scope(Long tenant, String factory, Header header) {
	}
}
