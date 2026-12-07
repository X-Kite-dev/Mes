package com.kitex.mom.mes.dto;

import com.kitex.mom.mes.dto.MesProductionShiftTimeDTO.Scope;
import com.kitex.mom.mes.dto.MesProductionTimeDTO.Fact;

import java.time.LocalDate;
import java.util.List;

/** 已授权工时复核岗位按原申报人员回查的只读合同。 */
public final class MesProductionPersonTimeDTO {

	private MesProductionPersonTimeDTO() {
	}

	/** 同一 MES 快照内的人员汇总、实际班次范围及原申报证据页。 */
	public record Result(
			/** 固定协议 MES_PRODUCTION_PERSON_TIME_V1。 */ String contract,
			/** 实际授权租户主键文本。 */ String tenantId,
			/** 实际授权工厂编码。 */ String factoryCode,
			/** 已核原工时范围及原申报详情页码。 */ Scope scope,
			/** 读取观察时刻，保留微秒。 */ String observedAt,
			/** 选择的实际班次归集键，可空。 */ String bucketKey,
			/** 所选班次及冻结、参考或待核依据。 */ Shift shift,
			/** 所选人员分组键，可空。 */ String personKey,
			/** 人员页码，从一开始。 */ int personPage,
			/** 每页人员分组数。 */ int personSize,
			/** 人员分组总数，含身份待核组。 */ int personTotal,
			/** 整个范围的核定工时，人员筛选仅限制详情页。 */ Summary summary,
			/** 当前页的人员分组。 */ List<Person> people,
			/** 所选人员的分组与汇总，可独立于当前人员页。 */ Person selectedPerson,
			/** 所选条件的原申报和裁剪区间。 */ List<Detail> details,
			/** 所选条件的完整证据分段数。 */ int detailTotal,
			/** 读不到、归属不明或有冲突的来源说明。 */ List<String> dataGaps) {
	}

	/** 班次窗口只是本次人员统计的时点归集依据。 */
	public record Shift(
			/** 统计班次键。 */ String key,
			/** 冻结接班、现行班历参考或归属待核。 */ String source,
			/** 班次开始日，跨午夜仍归开始日。 */ LocalDate shiftDate,
			/** 原班次实例编码。 */ String shiftCode,
			/** 原班次实例名称。 */ String shiftName,
			/** 完整班次起始时刻，含起点。 */ String windowStart,
			/** 完整班次结束时刻，不含终点。 */ String windowEnd,
			/** 归属待核原因，可空。 */ String reason) {
	}

	/** 所有时间单位为人秒；缺有效批准原件时为空。条数按原申报主键去重。 */
	public record Summary(
			/** 加工人时，同一人员同类重叠取并集。 */ String processingSeconds,
			/** 准备人时，同一人员同类重叠取并集。 */ String preparationSeconds,
			/** 准备和加工按同一人员求时间并集后的有效总人时。 */ String effectiveSeconds,
			/** 同一人员同时存在有效准备与加工申报的重叠人时。 */ String classificationOverlapSeconds,
			/** 整个范围原申报数，含待审、作废和身份待核。 */ int sourceCount,
			/** 状态为待作废且仍计入有效总量的原申报数。 */ int voidPendingCount,
			/** 未计入实名时间的原申报数。 */ int notCountedCount,
			/** 缺少可核实名主键的原申报数。 */ int identityPendingCount) {
	}

	/** 原实名人员或独立待核分组，显示名称仅取申报快照。 */
	public record Person(
			/** 选择人员和翻页时的服务端分组键。 */ String key,
			/** 是否有可核的实名主键。 */ boolean verified,
			/** 原实名用户主键文本，待核身份为空。 */ String workerId,
			/** 原申报账号编码，仅用于展示，可空。 */ String workerCode,
			/** 原申报姓名，仅用于展示，可空。 */ String workerName,
			/** 此人员同口径的独立汇总。 */ Summary summary) {
	}

	/** 申报原值和当前分段，未批准或已作废记录仍可回查。 */
	public record Detail(
			/** 人员分组键。 */ String personKey,
			/** 原申报主键、派工、人员、状态及事实。 */ Fact fact,
			/** 原申报开始时刻，可空。 */ String sourceStartTime,
			/** 原申报结束时刻，可空。 */ String sourceEndTime,
			/** 选定班次或查询窗裁剪起点，可空。 */ String windowStart,
			/** 选定班次或查询窗裁剪终点，可空。 */ String windowEnd,
			/** 此条裁剪区间秒数，汇总可去掉重叠秒。 */ String seconds,
			/** 是否按批准状态与实名依据计入。 */ boolean included,
			/** 无法计入或区间归属待核说明，可空。 */ String issue) {
	}
}
