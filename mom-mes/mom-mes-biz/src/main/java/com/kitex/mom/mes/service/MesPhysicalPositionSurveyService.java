package com.kitex.mom.mes.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.kitex.mom.mes.dto.MesPhysicalPositionSurveyDTO;
import com.kitex.mom.mes.entity.MesPhysicalPositionSurveyEntity;

import java.util.List;

/**
 * 永久位置采集与受控决策；不开放通用CRUD，不改变库存或产量。
 */
public interface MesPhysicalPositionSurveyService extends IService<MesPhysicalPositionSurveyEntity> {
    /**
     * 原号、原正文保存完整观察，服务器在同事务重读全部真实来源。
     */
    MesPhysicalPositionSurveyDTO.Receipt capture(String requestId, String rawJson);

    /**
     * 独立原操作号；异人确认/驳回或本人取消，原采集内容不可改。
     */
    MesPhysicalPositionSurveyDTO.Receipt decide(String requestId, String operationRequestId, String rawJson);

    /**
     * 独立最新原账恢复；不重投、重开或根据当前库存猜原结果。
     */
    MesPhysicalPositionSurveyDTO.Receipt receipt(String requestId);

	/**
	 * 在已核实际工厂读取权限的事务中核原采集与冻结板位，用于同域拼板追溯。
	 * @param tenant 当前实名租户
	 * @param factory 已核权限的实际工厂
	 * @param surveyId 明确选择的原采集 ID
	 * @return 只供服务内聚合的原工程、观察和确认原件
	 */
	PanelEvidence panelEvidence(long tenant, String factory, long surveyId);

	/** 已校验原观察、原决议及冻结工程顺序。 */
	record PanelEvidence(MesPhysicalPositionSurveyEntity row, MesPhysicalPositionSurveyDTO.Receipt receipt,
			List<MesPhysicalPositionSurveyDTO.Slot> positions, List<String> positionCodes, String outputUnit) {
	}
}
