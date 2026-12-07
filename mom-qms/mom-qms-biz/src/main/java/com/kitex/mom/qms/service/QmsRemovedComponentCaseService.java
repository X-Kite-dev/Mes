package com.kitex.mom.qms.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.mom.mes.api.feign.RemoteMesInventoryQualityCaseService;
import com.kitex.mom.mes.dto.MesInventoryQualityOrigin;
import com.kitex.mom.mes.dto.MesRemovedComponentReceipt;
import com.kitex.mom.qms.entity.QmsBadInfoEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 按已接收旧件登记同一质量案件。隔离库存由MES先提交，QMS沿MES原号幂等登记。
 */
@Service
@RequiredArgsConstructor
public class QmsRemovedComponentCaseService {

	private final RemoteMesInventoryQualityCaseService mes;
	private final QmsBadInfoService cases;

	/**
	 * 核对原双码和实名归属，使用正式NCR服务登记物料、整件数量及隔离事实。
	 * 两次服务提交间中断时，质检可沿同一收件恢复。
	 * @param command 原预览身份、隔离标签及旧件码
	 * @return 已回读的原案件、NCR和物理状态
	 */
	public JsonNode register(MesRemovedComponentReceipt.Confirm command) {
		if (command == null || command.scan() == null) {
			throw new CheckedException("须提供已接收的旧件双码");
		}
		JsonNode source = sameSource(mes.openRemovedComponentQuality(command), command, "原旧件MES隔离案件结果未知");
		String caseId = source.path("caseId").textValue();
		if (caseId == null || !caseId.matches("[1-9][0-9]{0,18}")) {
			throw new CheckedException("原旧件未取得精确MES隔离案件");
		}
		long id;
		try {
			id = Long.parseLong(caseId);
		}
		catch (NumberFormatException failure) {
			throw new CheckedException("MES隔离案件主键超出范围");
		}
		cases.add(new QmsBadInfoEntity()
				.setResourceType(MesInventoryQualityOrigin.REMOVED_COMPONENT_RESOURCE)
				.setResourceTaskId(id));
		JsonNode registered = sameSource(mes.previewRemovedComponent(command.scan()), command, "请按原双码核对NCR登记结果");
		if (!caseId.equals(registered.path("caseId").textValue())
				|| registered.path("ncrNo").asText("").isBlank()) {
			throw new CheckedException("原NCR登记结果待核对，请查同一旧件");
		}
		return registered;
	}

	/** 只承认来自同一组织、人员和已接收实物的有效回读。 */
	private JsonNode sameSource(R<JsonNode> response, MesRemovedComponentReceipt.Confirm command, String message) {
		if (response == null || !response.isOk() || response.getData() == null) {
			throw new CheckedException(response != null && response.getMsg() != null ? response.getMsg() : message);
		}
		JsonNode source = response.getData();
		if (!"RECEIVED".equals(source.path("status").textValue())
				|| !source.path("tenantId").asText("").equals(command.expectedTenantId())
				|| !source.path("factoryCode").asText("").equals(command.expectedFactoryCode())
				|| !source.path("actorUserId").asText("").equals(command.expectedActorUserId())
				|| !source.path("swapId").asText("").equals(command.swapId())
				|| !source.path("isolationLabel").asText("").equals(command.scan().isolationLabel())
				|| !source.path("oldSerial").asText("").equals(command.scan().oldSerial())) {
			throw new CheckedException("返回的旧件实物或登记归属与原预览不一致");
		}
		return source;
	}

}
