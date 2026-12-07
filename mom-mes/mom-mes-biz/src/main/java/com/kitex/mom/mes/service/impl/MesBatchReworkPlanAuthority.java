package com.kitex.mom.mes.service.impl;

import cn.hutool.json.JSONUtil;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.mapper.MesBatchReworkInputMapper;
import com.kitex.mom.mes.mapper.MesBatchReworkPlanMapper;
import lombok.RequiredArgsConstructor;
import org.postgresql.util.PSQLException;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 批返工执行方案沿当前实物接收和正式批准份额校验，原实物退回后须按新接收重新编制。 */
@Component
@RequiredArgsConstructor
class MesBatchReworkPlanAuthority {

	private final MesBatchReworkPlanMapper mapper;
	private final MesBatchReworkInputMapper capabilities;

	/** 工位签收只开放已批准补料的准备窗口，直接领用判退实物仍由独立原账保护。 */
	void requireMaterialPreparation(MesTaskEntity task) {
		if (!Boolean.TRUE.equals(capabilities.available(
				"mom_mes.batch_rework_material_preparation_ready_575(bigint,text,bigint)"))) {
			throw new CheckedException("批返工补料尚未就绪，请核对第575节及MomMES运行权限");
		}
		if (!Boolean.TRUE.equals(mapper.preparationReady(task.getTenantId(), task.getFactoryCode(), task.getId()))) {
			throw new CheckedException("批返工须由指定工位接收后、开工前，按原批准方案办理补料");
		}
	}

	/** 通过专用冻结建单原号识别批返工草稿。 */
	static boolean owns(MesTaskEntity task) {
		return task != null && MesBatchReworkDraftAuthority.owns(task.getReworkRequestId());
	}

	/** 按服务已核实的当前工单查询接收状态，供方案编制和复核共同回读。 */
	Input read(MesTaskEntity task) {
		return input(task, null);
	}

	/**
	 * 在实际编制或复核事务中持有此批实物的交接锁。页面观察的动作只用于比较。
	 * @param expectedAction 提案所看到或方案已冻结的正式接收动作 UUID
	 * @return 当前仍有效的同一实物接收摘要
	 */
	Input requireReceived(MesTaskEntity task, String expectedAction) {
		if (!isUuid(expectedAction)) {
			throw new CheckedException("请刷新返工单，按当前已接收的实物编制或复核方案");
		}
		return input(task, expectedAction);
	}

	/** 精确读取批准范围内各原报工的数量，动态实例逐原报告匹配。 */
	Map<Long, Integer> approvedReportQuantities(MesTaskEntity task) {
		String raw = mapper.approvedReports(task.getTenantId(), task.getFactoryCode(), task.getId());
		if (raw == null) {
			throw new CheckedException("批返工未核到原批准报工份额");
		}
		var quantities = new LinkedHashMap<Long, Integer>();
		var entries = JSONUtil.parseArray(raw);
		if (entries.isEmpty() || entries.size() > 50) {
			throw new CheckedException("批返工原批准报工行数不符");
		}
		for (int index = 0; index < entries.size(); index++) {
			var item = entries.getJSONObject(index);
			long reportId = Long.parseLong(item.getStr("reportId"));
			int quantity = Integer.parseInt(item.getStr("quantity"));
			if (reportId <= 0 || quantity < 1 || quantity > 5000 || quantities.putIfAbsent(reportId, quantity) != null) {
				throw new CheckedException("批返工原批准报工身份或数量不符");
			}
		}
		int approvedQuantity = quantities.values().stream().mapToInt(Integer::intValue).sum();
		if (task.getNoticeNum() == null || task.getNoticeNum().compareTo(BigDecimal.valueOf(approvedQuantity)) != 0) {
			throw new CheckedException("原批准份额之和与批返工工单数量不一致");
		}
		return quantities;
	}

	private Input input(MesTaskEntity task, String expectedAction) {
		String raw;
		try {
			raw = mapper.currentInput(task.getTenantId(), task.getFactoryCode(), task.getId(), expectedAction);
		} catch (DataAccessException error) {
			if (error.getMostSpecificCause() instanceof PSQLException pg && "P0001".equals(pg.getSQLState())
					&& pg.getServerErrorMessage() != null) {
				throw new CheckedException(pg.getServerErrorMessage().getMessage(), error);
			}
			throw new CheckedException("暂时无法核对返工实物接收，请检查第571节及当前工厂", error);
		}
		if (raw == null) {
			throw new CheckedException("未核到该返工草稿的实物交接");
		}
		var value = JSONUtil.parseObj(raw);
		String state = value.getStr("state");
		String action = value.getStr("actionId");
		String version = value.getStr("version");
		if (!task.getTenantId().toString().equals(value.getStr("tenantId"))
				|| !task.getFactoryCode().equals(value.getStr("factoryCode"))
				|| !task.getId().toString().equals(value.getStr("workOrderId"))
				|| !task.getCode().equals(value.getStr("workOrderCode"))
				|| !task.getReworkRequestId().equals(value.getStr("requestId"))
				|| state == null || !Set.of("READY", "RECEIVED", "RETURNED").contains(state)
				|| version == null || !version.matches("0|[1-9][0-9]{0,9}")
				|| ("READY".equals(state) ? action != null || !"0".equals(version) : !isUuid(action) || "0".equals(version))
				|| (expectedAction != null && (!"RECEIVED".equals(state) || !expectedAction.equals(action)))) {
			throw new CheckedException("实际工厂、返工工单或当前接收凭证不一致，请重新核对");
		}
		return new Input(state, action, version);
	}

	private static boolean isUuid(String value) {
		if (value == null || value.length() != 36 || "00000000-0000-0000-0000-000000000000".equals(value)) {
			return false;
		}
		try {
			return UUID.fromString(value).toString().equals(value);
		} catch (IllegalArgumentException invalid) {
			return false;
		}
	}

	/**
	 * @param state 待接收、已接收或已退回
	 * @param actionId 最近一次实际交接动作，尚待接收时为空
	 * @param version 实际交接的顺序版本，文本用于客户端精确比较
	 */
	record Input(String state, String actionId, String version) {
	}
}
