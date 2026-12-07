package com.kitex.mom.mes.dto;

import java.util.List;

/**
 * 新发起安灯时，所选异常类型当前生效的分类规则和可选故障。
 *
 * @param typeCode 当前租户及实际工厂中的异常类型编码
 * @param mode 故障分类采集方式，LEGACY 表示旧异常类型未配置
 * @param items 可选的当前工厂 TPM 故障分类，由目录管理
 */
public record AndonFaultOptions(String typeCode, Mode mode, List<Item> items) {

	public enum Mode {
		/** 旧异常类型尚未维护分类规则。 */
		LEGACY,
		/** 不采集故障分类。 */
		NONE,
		/** 可以记录一个当前工厂的故障分类。 */
		OPTIONAL,
		/** 受理时必须有一个当前工厂的有效故障分类。 */
		REQUIRED
	}

	/**
	 * 安灯可选择的真实故障分类。
	 *
	 * @param id TPM 故障分类主键文本，避免终端损失 ID 精度
	 * @param name TPM 目录当前名称
	 */
	public record Item(String id, String name) {
	}

	/**
	 * 首次受理安灯时保存的异常及故障快照。
	 *
	 * @param typeName 受理时的异常类型名称
	 * @param mode 受理时生效的分类模式
	 * @param fault 受理时核定的故障分类，可空
	 */
	public record Selection(String typeName, Mode mode, Item fault) {
	}
}
