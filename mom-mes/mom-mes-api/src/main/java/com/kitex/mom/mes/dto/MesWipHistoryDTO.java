package com.kitex.mom.mes.dto;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 线边和在途历史读合同。同物料同原单位的数量以精确文本返回。 */
public interface MesWipHistoryDTO {

	/** 开账及本次观察时点使用北京时间。 */
	record Context(
			/** 当前授权租户。 */ String tenantId,
			/** 当前实际工厂。 */ String factoryCode,
			/** 期初采集的实际时间。 */ LocalDateTime openingAt,
			/** 可查询的首个日末余额所属日期。 */ LocalDate firstDay,
			/** 今日可查截至本次查询的余额。 */ LocalDate today,
			/** 本次统计观察时间。 */ LocalDateTime observedAt) {
	}

	/** 一天的原量余额，缺原账依据时数量为空。 */
	record Day(
			/** 余额所属业务日。 */ LocalDate day,
			/** 正向在制线边余额。 */ String line,
			/** 真实剩余在途余额。 */ String transit,
			/** 线边余额中锁定、隔离或待判的数量。 */ String restricted,
			/** 同物料同原单位的线边加在途。 */ String total,
			/** 当前仍有原数量或单位缺口的来源行数。 */ String invalidRows,
			/** 余额需复核或缺完整依据。 */ boolean pending,
			/** 当日截至本次观察的暂计余额。 */ boolean provisional) {
	}

	/** 同物料同单位的期间余额。平均仅使用已结束业务日。 */
	record Material(
			/** 物料原编码，空文本表示来源缺失。 */ String materialCode,
			/** 原单位，空文本表示来源缺失。 */ String unit,
			/** 最后一个已选日的余额。 */ Day ending,
			/** 期间平均日末在制量，可空。 */ String average,
			/** 参与平均的完整日数。 */ int completeDays,
			/** 按日末或当期暂计列示。 */ List<Day> days) {
	}

	/** 同一只读快照内的所选期间及全部有界物料分组。 */
	record View(
			/** 实际工厂和历史开账范围。 */ Context context,
			/** 生效期间起始日，包含。 */ LocalDate from,
			/** 生效期间结束日，包含。 */ LocalDate to,
			/** 按原物料精确筛选时的编码，可空。 */ String materialCode,
			/** 物料和原计量单位分组。 */ List<Material> materials) {
	}

	/** 一笔真实库存或转运记账的开账、变更前或变更后原件。 */
	record Event(
			/** 库存历史原件主键。 */ String eventId,
			/** 该次实际记账时间。 */ LocalDateTime occurredAt,
			/** LINE 为线边，TRANSIT 为在途。 */ String sourceType,
			/** OPENING 开账、BEFORE 变更前、AFTER 变更后。 */ String side,
			/** 实时原库存或原转运主键。 */ String sourceId,
			/** 线边库存原来源单号或在途原派工编码，可空。 */ String sourceBillCode,
			/** 源报工主键，可空。 */ String reportId,
			/** 源行冻结的原始数量文本，可空。 */ String rawQuantity,
			/** 本条对所查单位余额的带符号影响。 */ String quantityDelta,
			/** 本条对线边受限量的带符号影响。 */ String restrictedDelta,
			/** 数量或物料／单位来源不全。 */ boolean invalid,
			/** 原物理库存或在途状态。 */ String stockStatus,
			/** 原库存质检状态，可空。 */ String inspectionStatus,
			/** 在途当前变更绑定的正式操作主键，可空。 */ String operationId,
			/** 在途当前变更绑定的正式动作，可空。 */ String operationCode,
			/** 原转运命令号，可空。 */ String requestId) {
	}

	/** 精确物料、日期及单位的记账证据页。 */
	record Evidence(
			/** 本次实际工厂和观察时点。 */ Context context,
			/** 生效业务日。 */ LocalDate day,
			/** 原物料编码，空文本表示缺失。 */ String materialCode,
			/** 原单位，空文本表示缺失。 */ String unit,
			/** 原证据当前页。 */ int page,
			/** 每页条数。 */ int size,
			/** 完整匹配范围的事件条数。 */ String total,
			/** 当前页的原标题及数量。 */ List<Event> rows) {
	}
}
