package com.kitex.mom.mes.dto;

import java.util.List;

/** 手工制程报废的审核与撤审原件。该履历记录单据审核与来源计划口径。 */
public final class MesScrapAuditHistoryDTO {

	private MesScrapAuditHistoryDTO() {
	}

	/** 当前单据状态与本厂正式审核履历，雪花主键和数量保留文本精度。 */
	public record View(
			/** 实际租户。 */ String tenantId,
			/** 实际工厂。 */ String factoryCode,
			/** 报废单原主键。 */ String scrapId,
			/** 当前审核轮次。 */ Integer currentVersion,
			/** 0 为待审核，1 为已审核。 */ String currentStatus,
			/** MANUAL 或原检验同步来源。 */ String sourceType,
			/** 由最近轮次起返回永久动作。 */ List<Event> events) {
	}

	/** 审核时冻结的数量、原单位和原业务依据。 */
	public record Event(
			/** 本动作原件号。 */ String id,
			/** 对应审核轮次。 */ int auditVersion,
			/** APPROVED、WITHDRAWN 或历史无审核原件的 LEGACY_WITHDRAWN。 */ String action,
			/** 作业人主键。 */ String actorId,
			/** 审核或撤审时的实际登录账号。 */ String actorAccount,
			/** 服务器记录的业务时刻，ISO 本地日期时间。 */ String occurredAt,
			/** 报废单的原物料。 */ String materialCode,
			/** 关联的原生产工单。 */ String workOrder,
			/** 该轮审核或撤审的正额，单位见 unit。 */ String quantity,
			/** 原审核采用的单位。 */ String unit,
			/** ENGINEERING 为冻结工程，DECLARED 为单据声明，MISSING 为原单缺失。 */ String unitBasis,
			/** 原报废分类编码。 */ String reasonCode,
			/** 审核原单的报废原因。 */ String reason,
			/** 撤审所对应的正式原审核号，历史原件缺失时为空。 */ String originalEventId) {
	}
}
