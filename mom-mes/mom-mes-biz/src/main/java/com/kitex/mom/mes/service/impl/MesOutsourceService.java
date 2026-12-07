package com.kitex.mom.mes.service.impl;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.mom.wms.api.feign.RemoteWmsMesOutsource;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.Board;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.Order;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.Reconciliation;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.Source;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/** MES 委外工序联到 WMS 实发、实收、退回及独立关单的已验原账。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MesOutsourceService {

	private static final Set<String> TERMINATED = Set.of("REJECTED", "CANCELLED");
	private static final Set<String> ORDER_STATES = Set.of("PENDING", "APPROVED", "CLOSED", "REJECTED", "CANCELLED");

	private final MesOutsourceOriginService origins;
	private final RemoteWmsMesOutsource wms;

	/** 仓库申请的原工序与产品、单位、下达量依据。 */
	public Source authorize(String operationId, String warehouse) {
		return origins.authorize(operationId, warehouse);
	}

	/**
	 * 先读同厂原工序并结束本地读取，再去 WMS 核库存原单。
	 * WMS 发起申请也会读取 MES，跨服务读取不持有原工序写锁。
	 */
	public Board board(String operationCode) {
		var origin = origins.byCode(operationCode).orElse(null);
		if (origin == null) {
			return new Board("NOT_OUTSOURCED", "此工序沿原生产方式办理", null, List.of());
		}
		var source = origin.source();
		var result = reconciliation(source);
		if (result == null || result.status() == null || result.orders() == null) {
			return unavailable(source);
		}
		return switch (result.status()) {
			case "FOUND" -> linked(origin, result.orders());
			case "NOT_REGISTERED" -> result.orders().isEmpty() ? unregistered(origin) : unavailable(source);
			case "NOT_INSTALLED" -> new Board("NOT_INSTALLED", "仓库尚未启用正式委外来源", source, List.of());
			case "FORBIDDEN" -> new Board("FORBIDDEN", "当前岗位需要原收发仓库的特殊收发查看权限", source, List.of());
			default -> unavailable(source);
		};
	}

	private Reconciliation reconciliation(Source source) {
		try {
			R<Reconciliation> reply = wms.read(source.operationId());
			return reply == null || !reply.isOk() ? null : reply.getData();
		}
		catch (RuntimeException exception) {
			log.warn("WMS外协原账读取失败，工厂={}，MES工序ID={}，异常={}", source.factoryCode(),
					source.operationId(), exception.getClass().getSimpleName());
			return null;
		}
	}

	private Board linked(MesOutsourceOriginService.Origin origin, List<Order> orders) {
		var source = origin.source();
		if (orders.isEmpty() || orders.stream().anyMatch(row -> !matches(source, row))
				|| orders.stream().filter(row -> !TERMINATED.contains(row.state())).count() > 1) {
			return unavailable(source);
		}
		var current = orders.stream().filter(row -> !TERMINATED.contains(row.state())).findFirst()
				.orElseGet(() -> orders.stream().max(Comparator.comparingLong(row -> Long.parseLong(row.orderId())))
						.orElseThrow());
		return new Board("FOUND", null, origin.withUnit(current.outputUnit()), orders);
	}

	private boolean matches(Source source, Order row) {
		if (row == null || !source.reference().equals(row.reference()) || row.state() == null
				|| !ORDER_STATES.contains(row.state()) || row.outputUnit() == null || row.outputUnit().isBlank()
				|| row.warehouseCode() == null || row.warehouseCode().isBlank() || row.orderId() == null
				|| row.issues() == null || row.deliveries() == null || row.plannedOutput() == null) {
			return false;
		}
		try {
			return Long.parseLong(row.orderId()) > 0
					&& new BigDecimal(source.quantity()).compareTo(new BigDecimal(row.plannedOutput())) == 0;
		}
		catch (NumberFormatException exception) {
			return false;
		}
	}

	private Board unregistered(MesOutsourceOriginService.Origin origin) {
		if (!origin.active()) {
			return new Board("INACTIVE", "原工序当前已结束或未下达", origin.source(), List.of());
		}
		try {
			return new Board("READY", null, origin.withUnit(origins.currentUnit(origin)), List.of());
		}
		catch (CheckedException exception) {
			return new Board("UNAVAILABLE", exception.getMessage(), origin.source(), List.of());
		}
		catch (RuntimeException exception) {
			return new Board("UNAVAILABLE", "暂时无法核定产品基本单位，请稍后重试", origin.source(), List.of());
		}
	}

	private Board unavailable(Source source) {
		return new Board("UNAVAILABLE", "仓库原账暂未核实，请稍后按同一工序重查", source, List.of());
	}
}
