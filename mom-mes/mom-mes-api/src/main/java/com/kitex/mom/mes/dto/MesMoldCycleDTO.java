package com.kitex.mom.mes.dto;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

/** 设备网关采集的生产段模次增量以及 MES 的永久采集回执。 */
public final class MesMoldCycleDTO {

	private MesMoldCycleDTO() {
	}

	/**
	 * 同一次真实生产段的设备计量窗口。时间使用与派工相同的工厂业务时间。
	 *
	 * @param sourceEventId IoT 冻结投递的永久来源事件号
	 * @param factoryCode 设备采集时的实际归属工厂
	 * @param deviceCode 原采集设备编码
	 * @param signalCode 设备产品定义的实际模次信号标识
	 * @param arrangeCode 采集期间实际开工的原派工编码
	 * @param runCode 车间与设备网关约定的同一实际生产段编号
	 * @param measuredFrom 本次增量的起始读数时间原文，使用 ISO 本地时间并保留小数秒
	 * @param measuredUntil 本次增量的结束读数时间原文，使用 ISO 本地时间并保留小数秒
	 * @param cycles 两次读数之间实际完成的模次数，单位为模
	 */
	public record Capture(String sourceEventId, String factoryCode, String deviceCode, String signalCode,
			String arrangeCode, String runCode, String measuredFrom, String measuredUntil,
			@JsonDeserialize(using = MesMoldRunDTO.WholeNumber.class) Integer cycles) {
	}

	/**
	 * 本次永久设备采集结果。它用于约束原报工的模次数。
	 *
	 * @param id MES 采集主键文本
	 * @param measurement 设备投递的原业务事实
	 */
	public record Evidence(String id, Capture measurement) {
	}

	/**
	 * 已取得的业务结果。用于区分确定拒绝与投递响应未知。
	 * @param evidence 已登记的原设备计量，明确拒绝时为空
	 * @param rejection 经业务校验后的拒绝原因，登记成功时为空
	 */
	public record Result(Evidence evidence, String rejection) {
	}
}
