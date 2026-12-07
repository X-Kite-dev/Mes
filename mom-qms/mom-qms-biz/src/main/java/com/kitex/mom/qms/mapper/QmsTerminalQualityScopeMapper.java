package com.kitex.mom.qms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** 以原工单和冻结工程核定唯一产出末序，所有读取显式限定实际组织。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface QmsTerminalQualityScopeMapper {

	/** 核对原工单和原工序表目录、当前角色的模式使用权与读取权。 */
	boolean available();

	/** 核对第 547 节节点读取函数及其依赖能否由当前数据库角色直接执行。 */
	boolean nodeEvidenceAvailable();

	/**
	 * 取当前组织的精确工单和唯一冻结末序。同厂同号包含历史版本，不以活行或给定主键掩盖编码复用。
	 *
	 * @param tenant 已授权的实际租户
	 * @param factory 已授权的实际工厂
	 * @param orderCode 精确原工单号
	 * @param orderId 可选的原工单主键，提供时须与精确原工单号同时匹配
	 * @return 当前核定状态，拒绝时不披露其他工单身份
	 */
	Scope resolve(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("orderCode") String orderCode, @Param("orderId") Long orderId);

	/**
	 * 读取第 547 节的原受理总体及首判证据。调用方仅复用原实物证据，独立判断终局。
	 *
	 * @param tenant 已授权的实际租户
	 * @param factory 已授权的实际工厂
	 * @param orderCode 已核原工单号
	 * @param routeNodeCode 已核冻结末序稳定节点
	 * @param fromAt MES 受理期间开始（含）
	 * @param toAt MES 受理期间结束（不含）
	 * @param limit 原来源上限，函数额外返回一行用于判定超过上限
	 * @return 原范围 JSON，身份不明时为空，原异常向调用方报告
	 */
	String nodeEvidence(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("orderCode") String orderCode, @Param("routeNodeCode") String routeNodeCode,
			@Param("fromAt") LocalDateTime fromAt, @Param("toAt") LocalDateTime toAt, @Param("limit") int limit);

	/**
	 * 读取期间内未能唯一关联原工序的报告，以及无任何时点而不能归入期间的候选。
	 * 已被第 547 节收录的末序有时间来源不在这里重复返回。
	 *
	 * @param tenant 已授权的实际租户
	 * @param factory 已授权的实际工厂
	 * @param orderId 已核原工单主键
	 * @param operationId 已核产出末序工序任务主键
	 * @param fromAt MES 受理期间开始（含）
	 * @param toAt MES 受理期间结束（不含）
	 * @param limit 包含超出业务上限时用于提示的额外一行
	 * @return 缺证的正常报工和直报不良原件，缺有效时间的末序原件优先返回
	 */
	List<OriginGap> originGaps(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("orderId") Long orderId, @Param("operationId") Long operationId,
			@Param("fromAt") LocalDateTime fromAt, @Param("toAt") LocalDateTime toAt, @Param("limit") int limit);

	/** 已校验的唯一冻结末序；组织或工单不能核对时不返回原对象身份。 */
	record Scope(
			/** READY 为已核范围，其余为不能统计的业务原因代码。 */ String state,
			/** 当前范围不能核定的业务提示，已核时为空。 */ String reason,
			/** 原生产工单主键。 */ Long orderId,
			/** 原生产工单编码。 */ String orderCode,
			/** 原产出末序工序任务主键。 */ Long operationId,
			/** 原产出末序工序任务编码。 */ String operationCode,
			/** 正式工程包中的稳定末序节点。 */ String routeNodeCode,
			/** 冻结的末序主工序编码。 */ String processCode,
			/** 同工单冻结 BOM 的生产物料编码。 */ String productCode,
			/** 原工程产出计量单位。 */ String unit,
			/** 本次实际下达采用的原工程发布主键。 */ Long engineeringReleaseId,
			/** 原工程包 UTF-8 字节的摘要。 */ String engineeringHash,
			/** 普通路线的冻结开关 NONE、REQUIRED 或 UNVERIFIED，每笔免检仍须核自己的报告。 */ String inspectionConfiguration,
			/** 冻结的普通检验阶段 JSON。开关关闭时为空数组，其他历史无冻结阶段时为空。 */ String inspectionStagesJson) {
	}

	/** 原报告归属或受理时点缺证保留为核对项，不能将其纳入已核范围。 */
	record OriginGap(
			/** REPORT 正常报工或 NG 直报不良。 */ String sourceKind,
			/** 原业务报告主键，按文本保留精度。 */ String reportId,
			/** 原受理请求号，历史可空。 */ String requestId,
			/** 原派工编码，历史可空。 */ String arrangeCode,
			/** 实际受理或已留存的原业务时点，全部缺失或时点为无穷时为空。 */ LocalDateTime reportedAt,
			/** 原实物对象模式，历史可空。 */ String mode,
			/** 原报告单位，历史未记录时为空。 */ String unit,
			/** 原报告数量，可核原数才回传。 */ BigDecimal quantity,
			/** 不能归入末序确定范围的原因。 */ String reason,
			/** 已定位至实际末序但无有效原业务时点，不能按期间直接读取节点统计。 */ Boolean blocksNodeRead) {
	}
}
