package com.kitex.mom.mes.dto;

import com.kitex.mom.mes.dto.MesProductionShiftTimeDTO.Scope;

import java.util.List;

/** 设备物理运行与原派工的期间核对合同。已核数量为精确秒数文本。 */
public interface MesEquipmentRuntimeDTO {

	/** 授权工厂的完整统计与当前生产段页，也可回看单段原采集。 */
	record View(
			/** 已证实查询所用的租户。 */ String tenantId,
			/** 当前实际工厂。 */ String factoryCode,
			/** 原生效工时过滤及页码。 */ Scope scope,
			/** 同一快照内的原生产段总数。 */ int total,
			/** 仍缺完整观察或归属的原生产段数。 */ int pending,
			/** 已核实际运行秒，可空。 */ String runSeconds,
			/** 已核派工窗内设备停机秒，可空。 */ String stopSeconds,
			/** 当前页生产段与设备证据状态。 */ List<Row> rows) {
	}

	/** 沿一次实际生产段回核区间、设备及观察。缺口始终有可查的原段。 */
	record Row(
			/** 原 MES 连续生产段主键。 */ String segmentId,
			/** 原 MES 派工主键。 */ String arrangeId,
			/** 原工单编码。 */ String taskCode,
			/** 原工序任务编码。 */ String operationCode,
			/** 原派工编码。 */ String arrangeCode,
			/** 原生产段的实际设备编码，可空。 */ String deviceCode,
			/** 按统计窗裁切后的开始，含。 */ String fromAt,
			/** 按统计窗裁切后的结束，不含。 */ String toAt,
			/** 本段已核设备运行秒，待核时为空。 */ String runSeconds,
			/** 本段已核设备停机秒，待核时为空。 */ String stopSeconds,
			/** 待核原因代码，完整时为空。 */ String issue,
			/** 已关联的独立观察条数，精确文本。 */ String observationCount,
			/** 授权下钻时的实际采集来源。 */ List<Observation> observations) {
	}

	/** 原设备观察发生在网关正式接收前，回查用独立属性原件主键。 */
	record Observation(
			/** 实际收录的 IoT 原属性主键。 */ String propertyId,
			/** 实际接入网关主键。 */ String gatewayId,
			/** 边缘来源自己的永久标识。 */ String sourceId,
			/** 原观察开始，业务时间。 */ String fromAt,
			/** 原观察结束，业务时间。 */ String toAt,
			/** 物理状态 RUN 或 STOP。 */ String state) {
	}
}
