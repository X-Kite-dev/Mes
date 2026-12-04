package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.util.List;

/**
 * 车间从单笔签收核对原线边库存及该库存的投料去向。
 * @param origin 所选签收与其首次接收入库流水；历史缺凭证时仍返回原签收
 * @param lines 此页按实际投料出库流水倒序排列
 * @param more 是否还有更早的记录
 */
@Schema(description = "原签收库存与投料去向")
public record MesReceiptFeedTraceDTO(Origin origin, List<Line> lines, boolean more) {

	/**
	 * @param noticeId 原收料通知主键文本
	 * @param receiptId 本笔签收主键文本，冲销操作沿其原签收查询
	 * @param material 实物物料编码
	 * @param batch 收料批次，可空
	 * @param unit 本笔签收的实物单位
	 * @param received 签收原量
	 * @param reversed 本笔签收是否已整笔冲销
	 * @param stockId 由原签收入库流水证明的库存行，历史缺凭证时为空
	 * @param stockBalance 原库存行当前账面量，已归档为零，缺库存记录时为空
	 */
	public record Origin(String noticeId, String receiptId, String material, String batch, String unit,
			String received, boolean reversed, String stockId, String stockBalance) {
	}

	/**
	 * @param outflowId 实际投料出库流水号
	 * @param feedId 已核实的原投料主键；早期出库缺对应原账时为空
	 * @param taskCode 原投料所属工单
	 * @param arrangeCode 原派工编码
	 * @param issued 该来源的原出库量，单位同签收行
	 * @param withdrawn 按本笔出库流水已入账的撤回量
	 * @param used 可归属该签收的净耗用范围，按实物单位
	 * @param remaining 可归属该签收的工位未耗范围，按实物单位
	 * @param demandRemaining 按冻结需求单位换算的未耗范围
	 * @param demandUsed 按冻结需求单位折算的本来源净实耗范围
	 * @param feedUsed 该投料主键下所有来源的净实耗合计，单位同签收行
	 * @param feedDemandUsed 该投料净实耗合计折回原工单需求单位，缺依据时为空
	 * @param demandUnit 冻结需求单位
	 * @param issue 原凭证、余额或换算依据不足时的原因
	 */
	public record Line(String outflowId, String feedId, String taskCode, String arrangeCode, String issued,
			String withdrawn, Interval used, Interval remaining, Interval demandRemaining, Interval demandUsed,
			String feedUsed, String feedDemandUsed, String demandUnit, String issue) {
	}

	/**
	 * @param minimum 来源数量下限，折算循环小数沿用产品约数口径
	 * @param maximum 来源数量上限，与下限相同表示计算结果相同
	 */
	public record Interval(String minimum, String maximum) {
	}

	/**
	 * 账内计算使用原单位十进制数。逐行来源与库存、出生明细匹配后才核算实耗与撤回。
	 * @param outflowId 出库流水号
	 * @param feedId 已匹配的投料主键
	 * @param taskCode 投料工单
	 * @param arrangeCode 原派工
	 * @param material 实物料号
	 * @param requirement 原需求料号
	 * @param substitute 原投料替代标记
	 * @param ratio 每一需求单位对应的实际数量
	 * @param issued 所选出库流水扣量
	 * @param proven 该行与投料出生主账、逐源账及签收库存均匹配
	 * @param feedQuantity 全部来源合计投料量
	 * @param feedUsed 该笔投料的净实耗合计
	 * @param posted 原投料各来源实际入账撤回量
	 * @param sourcePosted 本出库流水已入账撤回量
	 */
	public record Movement(Long outflowId, Long feedId, String taskCode, String arrangeCode, String material,
			String requirement, Boolean substitute, BigDecimal ratio, BigDecimal issued, boolean proven,
			BigDecimal feedQuantity, BigDecimal feedUsed, BigDecimal posted, BigDecimal sourcePosted) {
	}
}
