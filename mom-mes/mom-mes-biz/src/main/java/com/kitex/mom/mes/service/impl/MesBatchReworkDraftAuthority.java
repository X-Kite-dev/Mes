package com.kitex.mom.mes.service.impl;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.dto.MesBatchReworkDraftDTO.Command;
import com.kitex.mom.mes.dto.MesTaskReceiveDTO;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.mapper.MesBatchReworkDraftMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/** 批返工建单只承认已提交的本厂质检申请与正式库存判退原件。 */
@Component
@RequiredArgsConstructor
class MesBatchReworkDraftAuthority {

	private static final String PREFIX = "QMS-RW-BATCH-";

	private final MesActualFactoryAccessService factoryAccess;
	private final MesBatchReworkDraftMapper mapper;

	/** 批返工原号保留给本合同，通用处置建单禁止接收或认领。 */
	static boolean owns(String requestId) {
		return requestId != null && requestId.startsWith(PREFIX);
	}

	/**
	 * 核实名质检人员和实际工厂，锁定持久请求，或者回读已提交草稿。
	 * @param command 当前 QMS 送达的原请求身份
	 * @return 含原件生成参数的建单回执，已保存时带返工工单编码
	 */
	Intake lock(Command command) {
		String factory = factoryAccess.require("write");
		Long tenant = TenantContextHolder.getTenantId();
		if (command == null || !Objects.equals(tenant, command.tenantId())
				|| !factory.equals(command.factoryCode()) || !uuid(command.basisId())
				|| !uuid(command.actionId()) || !(PREFIX + command.basisId()).equals(command.requestId())) {
			throw new CheckedException("批返工建单请求与实际组织或原申请不符");
		}
		Long inspectionId = inspectionId(command.taskId());
		JSONObject source = requireReceipt(mapper.lockSource(tenant, factory, inspectionId, command.requestId()), command);
		if (!SecurityUtils.getUser().getId().toString().equals(source.getStr("requestedBy"))) {
			throw new CheckedException("请由原建单质检人员重试本申请");
		}
		if ("DRAFT".equals(source.getStr("state"))) {
			return new Intake(inspectionId, null, required(source, "workOrderCode"));
		}
		if (!"PENDING".equals(source.getStr("state"))) {
			throw new CheckedException("未找到已提交的批返工建单意向");
		}
		MesTaskReceiveDTO order = new MesTaskReceiveDTO();
		order.setReworkRequestId(command.requestId());
		order.setSourceInspectionType("PROCEDURE");
		order.setSourceInspectionTaskId(inspectionId);
		order.setSourceTaskCode(required(source, "originalMesTaskCode"));
		order.setSourceProduceTaskCode(required(source, "originalMesProduceTaskCode"));
		order.setMatCode(required(source, "materialCode"));
		order.setReworkProcessCode(required(source, "processCode"));
		order.setNoticeNum(new BigDecimal(required(source, "quantity")));
		order.setReworkReason(required(source, "reason"));
		return new Intake(inspectionId, order, null);
	}

	/** 同事务绑定实际草稿与批准的来源份额，凭证与新单必须一起提交。 */
	void bind(Command command, Long inspectionId, MesTaskEntity draft) {
		JSONObject receipt = requireReceipt(mapper.bind(command.tenantId(), command.factoryCode(), inspectionId,
				command.requestId(), draft.getId()), command);
		if (!"DRAFT".equals(receipt.getStr("state")) || !draft.getCode().equals(receipt.getStr("workOrderCode"))
				|| !draft.getId().toString().equals(receipt.getStr("workOrderId"))) {
			throw new CheckedException("批返工草稿与原件绑定失败，请保留原申请重试");
		}
	}

	private static JSONObject requireReceipt(String raw, Command command) {
		if (raw == null) {
			throw new CheckedException("原批返工建单意向尚未提交或原件不可核实");
		}
		JSONObject receipt = JSONUtil.parseObj(raw);
		if (!command.requestId().equals(receipt.getStr("requestId"))
				|| !command.basisId().equals(receipt.getStr("basisId"))
				|| !command.actionId().equals(receipt.getStr("actionId"))) {
			throw new CheckedException("批返工库存原件与建单回执身份不一致");
		}
		return receipt;
	}

	private static String required(JSONObject source, String field) {
		String value = source.getStr(field);
		if (value == null || value.isBlank()) {
			throw new CheckedException("批返工建单缺少实际来源、工序或数量原件");
		}
		return value;
	}

	private static Long inspectionId(String value) {
		try {
			long id = Long.parseLong(value);
			if (id > 0 && Long.toString(id).equals(value)) {
				return id;
			}
		} catch (NumberFormatException invalid) {
			throw new CheckedException("原工序检验任务编号无效", invalid);
		}
		throw new CheckedException("原工序检验任务编号无效");
	}

	private static boolean uuid(String value) {
		if (value == null || value.length() != 36) {
			return false;
		}
		try {
			return UUID.fromString(value).toString().equals(value);
		} catch (IllegalArgumentException invalid) {
			return false;
		}
	}

	/** 本事务锁定的检验原号、首次建单参数及已提交的工单编码。 */
	record Intake(Long inspectionId, MesTaskReceiveDTO order, String existingCode) {
	}
}
