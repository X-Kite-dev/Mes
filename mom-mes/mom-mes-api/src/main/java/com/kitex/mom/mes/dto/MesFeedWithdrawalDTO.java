package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/** 对原投料的一笔实际出库流水提出撤料申请；接口中的主键与精确数量均以文本传输。 */
public final class MesFeedWithdrawalDTO {

	private MesFeedWithdrawalDTO() {
	}

	/**
	 * @param requestId 首次提交生成的请求号，未知结果重试时沿用
	 * @param expectedTenantId 打开原凭证时的租户主键
	 * @param expectedFactoryCode 打开原凭证时的工厂编码
	 * @param sourceFingerprint 原出库来源行的冻结指纹
	 * @param quantity 按投料基本单位申请的精确正数
	 * @param reason 撤回原料的业务原因
	 */
	public record Submit(
			@Schema(description = "原提交请求号") UUID requestId,
			@Schema(description = "预期租户主键文本") String expectedTenantId,
			@Schema(description = "预期实际工厂") String expectedFactoryCode,
			@Schema(description = "来源行冻结指纹") String sourceFingerprint,
			@Schema(description = "撤料数量文本") String quantity,
			@Schema(description = "撤料原因") String reason) {
	}

	/**
	 * @param expectedTenantId 打开原申请时的租户主键文本
	 * @param expectedFactoryCode 申请实际所属工厂
	 * @param outcome POSTED 表示按原实物入账，REJECTED 表示驳回
	 * @param countedQuantity 按原单位实点的数量，驳回为空
	 * @param observedCode 现场读取的条码、批次或库位编码，驳回为空
	 * @param note 复核依据或驳回原因
	 */
	public record Review(String expectedTenantId, String expectedFactoryCode, String outcome,
			String countedQuantity, String observedCode, String note) {
	}

	/**
	 * @param id 撤料申请主键文本
	 * @param requestId 原提交请求号
	 * @param feedId 原投料主键文本
	 * @param outflowId 原出库流水主键文本
	 * @param stockId 原线边库存行主键文本
	 * @param sourceFingerprint 原出库来源行的冻结指纹
	 * @param unit 原投料计量单位
	 * @param quantity 申请数量文本
	 * @param sourceMinimum 提交时该来源可证明的最少未耗量
	 * @param stockQuantity 提交时原线边库存行结存，独立于投料未耗量
	 * @param reason 原申请原因
	 * @param status PENDING 待复核、CANCELLED 已取消、REJECTED 已驳回、POSTED 已入账
	 * @param applicantId 实名申请人主键文本
	 * @param createBy 申请时账号
	 * @param createTime 申请时间
	 * @param updateTime 取消时间，尚未取消时为空
	 * @param reviewName 复核人账号
	 * @param reviewNote 现场复核意见
	 * @param reviewTime 复核时间
	 * @param inflowId 撤料入库流水主键文本
	 * @param postedStockBefore 入账前原库位结存，单位同申请
	 * @param postedStockAfter 入账后原库位结存，单位同申请
	 */
	@Schema(description = "原投料撤料申请回执")
	public record Receipt(String id, String requestId, String feedId, String outflowId, String stockId,
			String sourceFingerprint, String unit, String quantity, String sourceMinimum, String stockQuantity,
			String reason, String status, String applicantId, String createBy, LocalDateTime createTime, LocalDateTime updateTime,
			String reviewName, String reviewNote, LocalDateTime reviewTime, String inflowId,
			String postedStockBefore, String postedStockAfter) {
	}

	/**
	 * 服务端已经核对实名身份和原组织的登记参数。
	 * @param id 新申请主键
	 * @param requestId 提交原号
	 * @param tenantId 实际租户
	 * @param factoryCode 已授权工厂
	 * @param feedId 原投料主键
	 * @param outflowId 原出库流水主键
	 * @param fingerprint 原来源指纹
	 * @param quantity 按原单位申请的数量
	 * @param reason 已核实的业务原因
	 * @param actor 实名人员主键
	 * @param username 当前账号
	 */
	public record Registration(long id, String requestId, long tenantId, String factoryCode, long feedId, long outflowId,
			String fingerprint, BigDecimal quantity, String reason, long actor, String username) {
	}
}
