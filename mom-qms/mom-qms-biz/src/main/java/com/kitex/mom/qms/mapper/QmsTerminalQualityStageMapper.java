package com.kitex.mom.qms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

/** 读取末序原报工冻结的普通检验阶段及可核的当前任务、事件和 MES 应用。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface QmsTerminalQualityStageMapper {

	/** @return 当前数据库账号可读取组成阶段事实的目录。 */
	boolean available();

	/** @return 当前数据库角色可调用的晚生成末检核对版本，未部署或未获权时为 0。 */
	int lateLastVersion();

	/** @return 当前角色可读取各阶段全检原件和实际库存放行证明时为真。 */
	boolean wholeEvidenceAvailable();

	/** @return 当前角色可读取正式抽样批接收和实际库存放行证明时为真。 */
	boolean samplingEvidenceAvailable();

	/** @return 当前数据库角色可调用原检验部分处置净放行核对时为真。 */
	boolean partialDispositionAvailable();

	/**
	 * 批量读取同一原工单、末序的数量型报告。缺出生冻结阶段时不返回原件，空阶段为明确免检。
	 * 同一阶段可有多条任务。无法核对任务归属时仅返回阶段缺口。
	 *
	 * @param tenant 当前授权租户
	 * @param factory 当前授权实际工厂
	 * @param orderId 原生产工单主键
	 * @param operationId 实际冻结末序任务主键
	 * @param unit 原计量单位
	 * @param reportIds 已核原量及范围的正常报工主键
	 * @param lateLastVersion 当前账号实际可调用的晚生成末检核对版本
	 * @param wholeEvidence 启用具备实际目录和权限的跨阶段全量取证
	 * @param samplingEvidence 启用具备实际目录和权限的整批抽样接收取证
	 * @param partialDisposition 启用具备实际目录和权限的正常报工部分处置净放行取证
	 * @return 按原报工和冻结阶段排序的只读查证结果
	 */
	List<Fact> findStages(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("orderId") Long orderId,
			@Param("operationId") Long operationId, @Param("unit") String unit, @Param("reportIds") List<Long> reportIds,
			@Param("lateLastVersion") int lateLastVersion, @Param("wholeEvidence") boolean wholeEvidence,
			@Param("samplingEvidence") boolean samplingEvidence, @Param("partialDisposition") boolean partialDisposition);

	/** 一个原阶段及可选的原任务事实，供服务在同一快照汇集各任务状态。 */
	record Fact(
			/** 原正常报工主键。 */ String reportId,
			/** 原冻结的普通应检阶段，明示免检时为空值。 */ String stage,
			/** 原阶段当前候选报检记录数，缺数据时等于零。 */ int recordCount,
			/** 当前阶段无法核定完整性时的原因。 */ String stageIssue,
			/** 已证归属的 QMS 任务主键；历史无确认事实时为空。 */ String taskId,
			/** 真实报检申请号，和 MES 报检记录及 QMS 来源匹配。 */ String sourceRequestId,
			/** QMS 原任务的当前状态。 */ String qmsStatus,
			/** QMS 原任务的当前判断结果。 */ String qmsResult,
			/** 正式结果与实际应用的当前核对状态。 */ String state,
			/** 本任务当前缺口或未办事项。 */ String reason,
			/** 当前正式事件主键，未生成或证据冲突时为空。 */ String eventId,
			/** 当前正式检验事件类型。 */ String eventType,
			/** 原事件发生时刻，按带时区的数据库值读取。 */ OffsetDateTime occurredAt,
			/** 已核属同一事件的 MES 应用主键。 */ String applicationId,
			/** 本事件使整笔原量实际通过全部冻结阶段并放行时的原单位数量。 */ BigDecimal wholeReleased,
			/** 该整笔放行由至少一个已证抽样接收阶段参与。 */ boolean sampledRelease,
			/** 正式处置净放行份额 JSON，空数组表示已全部退回，缺证时为 null。 */ String releasedParts,
			/** 已核净放行对应的原报工待检余额，按原单位；无证据时为空。 */ BigDecimal dispositionPending,
			/** 已核净放行对应的原报工不合格待处置余额，按原单位；无证据时为空。 */ BigDecimal dispositionRejected) {
	}
}
