package com.kitex.mom.qms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.math.BigDecimal;
import java.util.List;

/** 从同一个直报不良隔离根的真实扣减和异岗复核中读取已关的部分处置。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface QmsTerminalQualityPartialDispositionMapper {

	/** @return 当前数据库账号是否可以读取部分处置所需的两端原件。 */
	boolean available();

	/**
	 * 批量读取数量型直报不良。只有同一来源全链完整、全部实际扣减均有正式结案时才返回份额。
	 * 一次整量处置由既有整份查询解释。同案各行返回相同的余额及原总体互斥证明。
	 *
	 * @param tenant 已核授权的租户主键
	 * @param factory 已核授权的工厂编码
	 * @param orderId 原工单主键
	 * @param operationId 原工单冻结的唯一末序任务主键
	 * @param unit 原计量单位
	 * @param ngIds 当前末序范围内已核的原直报不良主键
	 * @return 以原始数量账中的连续半开区间表示互斥的已关份额，不完整时保持无分类
	 */
	List<Portion> findPartialDispositions(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("orderId") Long orderId, @Param("operationId") Long operationId, @Param("unit") String unit,
			@Param("ngIds") List<Long> ngIds);

	/** 同案的一段已关原量及当前隔离余额，所有数量均沿原报工单位。 */
	record Portion(
			/** 原直报不良主键文本。 */ String reportId,
			/** 原隔离案件主键文本。 */ String caseId,
			/** 真实的原隔离根库存主键文本。 */ String rootStockId,
			/** FINAL_REJECTED 已报废，EXCEPTION_ACCEPTED 已例外接收。 */ String state,
			/** 此段永久扣减及正式结案的原量。 */ BigDecimal quantity,
			/** 区间起点，等于原量扣除本次扣减前根余额。 */ BigDecimal rangeStart,
			/** 区间结束且不含该点，等于原量扣除本次扣减后根余额。 */ BigDecimal rangeEnd,
			/** 尚隔离的根余额，包含已预约待复核部分。 */ BigDecimal isolatedBalance,
			/** 余额中的有效处置预约量，不应另加进总体。 */ BigDecimal reservedBalance,
			/** 同一决定原 EXECUTE 的主键文本。 */ String dispositionReceiptId,
			/** 同一决定异岗 VERIFY_PASS 的主键文本。 */ String verificationReceiptId,
			/** 此段实际报废、放行或让步的结果说明。 */ String reason,
			/** 可证同工单末序全历史仅有本原直报不良有效份额。 */ boolean soleTerminalOutput) {
	}
}
