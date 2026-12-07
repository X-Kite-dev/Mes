package com.kitex.mom.mes.dto;

import com.kitex.mom.mes.dto.MesProductionTimeDTO.Fact;
import com.kitex.mom.mes.dto.MesProductionTimeDTO.Metrics;
import com.kitex.mom.mes.dto.MesProductionTimeDTO.Query;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.util.List;

/** 按实际区间核对跨班生产工时的只读合同。 */
public final class MesProductionShiftTimeDTO {

	private static final DateTimeFormatter TIME = new DateTimeFormatterBuilder()
			.appendPattern("uuuu-MM-dd'T'HH:mm:ss")
			.appendFraction(ChronoField.NANO_OF_SECOND, 0, 6, true)
			.toFormatter();

	private MesProductionShiftTimeDTO() {
	}

	/** 按数据库微秒精度输出本地时刻，不受通用秒级序列化影响。 */
	public static String timeText(LocalDateTime value) {
		return value == null ? null : TIME.format(value);
	}

	/** 原统计条件回显，保留请求的实际时点和原派工筛选。 */
	public record Scope(
			/** 查询开始时刻，包含。 */ String startTime,
			/** 查询结束时刻，不包含。 */ String endTime,
			/** 工单原编码，可空。 */ String taskCode,
			/** 工序任务原编码，可空。 */ String produceTaskCode,
			/** 派工原编码，可空。 */ String arrangeCode,
			/** 派工原主键，可空。 */ String arrangeId,
			/** 派工实际车间筛选，可空。 */ String workshopCode,
			/** 原派工班次筛选，可空。 */ String shiftCode,
			/** 原实物标识，可空。 */ String identifier,
			/** 原实物标识类型，可空。 */ String identifierType,
			/** 原视图使用的分组，班次分析独立分组。 */ String groupBy,
			/** 证据页码，从 1 开始。 */ int detailPage,
			/** 证据页大小，单位条。 */ int detailSize) {
		/** 从已规范化查询投影；此视图保留精确秒以下边界。 */
		public static Scope from(Query query) {
			return new Scope(timeText(query.getStartTime()), timeText(query.getEndTime()), query.getTaskCode(),
					query.getProduceTaskCode(), query.getArrangeCode(), query.getArrangeId(), query.getWorkshopCode(),
					query.getShiftCode(), query.getIdentifier(), query.getIdentifierType(), query.getGroupBy(),
					query.getDetailPage(), query.getDetailSize());
		}
	}

	/** 同一 MES 读快照内按班次切割的完整汇总及当前证据页。 */
	public record Result(
			/** 固定协议 MES_PRODUCTION_SHIFT_TIME_V1。 */ String contract,
			/** 实际授权租户，按原主键文本传输。 */ String tenantId,
			/** 实际授权工厂编码。 */ String factoryCode,
			/** 原工单、派工及查询时窗；shiftCode 仍为派工原班次条件。 */ Scope scope,
			/** 本次观察时刻，进行中区间暂计至此。 */ String observedAt,
			/** 当前详情查询选中的班次桶，空表示全部。 */ String bucketKey,
			/** 完整原区间统计，单位为秒或人秒，不受来源分页影响。 */ Metrics totals,
			/** 按已冻结班次、现行班历参考和待核来源分组。 */ List<Bucket> buckets,
			/** 所选分组的当前证据页。 */ List<Slice> details,
			/** 所选分组的完整证据段数。 */ int detailTotal,
			/** 未取到、未计入或无法核定的班次及来源限制。 */ List<String> dataGaps) {
	}

	/** 同一班次实例或一种待核原因的工时。 */
	public record Bucket(
			/** 本查询内稳定键，用于详情分页。 */ String key,
			/** FROZEN_HANDOVER 已接班，CALENDAR_REFERENCE 现行班历参考，UNASSIGNED 待核。 */ String source,
			/** 班次开始所属日，跨午夜仍用原日期；待核时为空。 */ LocalDate shiftDate,
			/** 带日期的原班次实例编码；待核时为空。 */ String shiftCode,
			/** 冻结或当前配置的班次名称；待核时为空。 */ String shiftName,
			/** 完整班次开始时刻，包含。 */ String windowStart,
			/** 完整班次结束时刻，不包含。 */ String windowEnd,
			/** 待核原因；已明确的班次为空。 */ String reason,
			/** 派工秒、工件秒、人工人秒等各自归集。 */ Metrics metrics) {
	}

	/** 原工时事实及本查询按班次裁出的可审计区间。 */
	public record Slice(
			/** 此段对应的班次桶。 */ String bucketKey,
			/** 含原类型和原身份的正式工时事实。 */ Fact fact,
			/** 来源实际开始时刻，保留微秒，缺量时为空。 */ String sourceStartTime,
			/** 来源实际结束时刻，保留微秒，未闭合时为空。 */ String sourceEndTime,
			/** 此段开始时刻；不计入时为空。 */ String windowStart,
			/** 此段结束时刻；不计入时为空。 */ String windowEnd,
			/** 此段原长度，单位秒，尚未按资源去重；不计入时为空。 */ String seconds,
			/** 此段是否进入原指标统计。 */ boolean included,
			/** 此段是否含进行中暂计。 */ boolean ongoing,
			/** 来源或归属待核原因。 */ String issue) {
	}
}
