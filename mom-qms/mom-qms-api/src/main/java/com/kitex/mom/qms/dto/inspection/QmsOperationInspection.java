package com.kitex.mom.qms.dto.inspection;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.util.List;

/** 从生产工序核对已生成的检验任务、当前判定及该任务留存的检验项目。 */
public final class QmsOperationInspection {

	private QmsOperationInspection() {
	}

	/**
	 * @param inspectionId MES 生成记录保存的 QMS 任务主键
	 * @param factoryCode 打开生产工单时的工厂
	 * @param orderId 原 MES 工单主键文本
	 * @param orderCode 原生产工单号
	 * @param operationCode 工序任务号，同一道工序在不同节点的任务须区分
	 * @param processCode 工序主数据编码
	 * @param stage MES 生成记录的首检、中检或末检类型
	 * @param sourceRequestId 原报检请求号，历史记录可空
	 * @param routeNodeCode MES 工序任务的冻结节点，历史工单可空
	 */
	public record Query(@NotNull @Positive Long inspectionId, @NotBlank String factoryCode,
			@NotBlank String orderId, @NotBlank String orderCode, @NotBlank String operationCode,
			@NotBlank String processCode, @NotBlank String stage, String sourceRequestId, String routeNodeCode) {
	}

	/**
	 * @param tenantId 当前租户主键文本
	 * @param source 实际原任务的来源，节点取自可核实的生产依据
	 * @param status QMS 当前办理状态
	 * @param result 当前质量判定，尚未判定时可空
	 * @param usableNum QMS 当前可用数量，沿用原任务计量
	 * @param inspectedLot 原报检任务当前受检批量
	 * @param sampleCount 当前任务抽检件数
	 * @param handleResult 已办理的质量处置结果，可空
	 * @param standard 原任务的检验标准名称或原标准编号
	 * @param revision 当前留存的检验依据版本，历史依据不可用时为空
	 * @param method 当前依据中的抽样方式，如全检、固定或区间抽样
	 * @param items 按冻结顺序列出的实际检验项目，历史依据缺失时为空列表
	 */
	public record View(String tenantId, Query source, String status, String result, Integer usableNum,
			Integer inspectedLot, Integer sampleCount, String handleResult, String standard, Integer revision,
			String method, List<Item> items) {
	}

	/**
	 * @param id 任务内检验明细主键文本
	 * @param name 检验项目名称
	 * @param demand 冻结的项目要求
	 * @param testMethod 冻结的检验方法
	 * @param checkType 判定类型，布尔、范围、上限或下限
	 * @param lowerLimit 数值判定下限，可空
	 * @param upperLimit 数值判定上限，可空
	 * @param samples 本项目应检样本数
	 * @param ac 接收数，可空
	 * @param re 拒收数，可空
	 */
	public record Item(String id, String name, String demand, String testMethod, String checkType,
			Double lowerLimit, Double upperLimit, Integer samples, Integer ac, Integer re) {
	}
}
