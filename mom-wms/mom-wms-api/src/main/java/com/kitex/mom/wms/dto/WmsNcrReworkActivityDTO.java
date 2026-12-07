package com.kitex.mom.wms.dto;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 仓储原位返工统计的只读合同。数量沿冻结基本单位，以十进制文本传输。 */
public interface WmsNcrReworkActivityDTO {

	/** 完成和作废是作业账，放行和退回是独立的库存结果。 */
	enum Action {
		COMPLETE, VOID, RELEASE, RETURN
	}

	/** 有原仓读取权的仓库。停用仓可供核对历史。 */
	record Warehouse(
			/** 实际仓库编码。 */ String code,
			/** 仓库展示名称。 */ String name,
			/** 仓库当前启用状态。 */ boolean active) {
	}

	/** 查询范围。物料和隔离单有值时按原编码精确筛选。 */
	record Criteria(
			/** 实际原仓编码。 */ String warehouseCode,
			/** 起始业务日，包含当天。 */ LocalDate from,
			/** 结束业务日，包含当天。 */ LocalDate to,
			/** 原物料编码，可空。 */ String materialCode,
			/** 原隔离单号，可空。 */ String holdNo) {
	}

	/** 归于同一原单位的期间动作量。复核退回独立于完成登记的作废。 */
	record Total(
			/** 冻结基本单位。 */ String unit,
			/** 实际完成登记量，含后来作废的正向发生。 */ String completed,
			/** 原登记的作废量。 */ String voided,
			/** 期间登记量减期间作废量，跨期可为负。 */ String netCompleted,
			/** 独立复核后实际放行量。 */ String released,
			/** 独立复核后实际恢复隔离量，可含未登记完工的原件。 */ String returned) {
	}

	/** 单个实际动作及回查原账所需的身份。 */
	record Row(
			/** 原动作类型。 */ Action action,
			/** QMS 完成或 WMS 库存结果主键。 */ String eventId,
			/** 原动作的本地业务时间。 */ LocalDateTime happenedAt,
			/** WMS 起源返工处置主键。 */ String parentOperationId,
			/** QMS 处置明细编号。 */ String detailNo,
			/** 首次隔离单号。 */ String holdNo,
			/** 原实物冻结的唯一物料编码，不能确定时为空。 */ String materialCode,
			/** 原实物冻结的基本单位。 */ String unit,
			/** 正数原量，待核时为空。 */ String quantity,
			/** 本动作的原请求号。 */ String requestId,
			/** 绑定的完成登记主键，复核未完工退回时为空。 */ String completionId,
			/** WMS 永久回执主键，QMS 完成与作废动作为空。 */ String wmsResultId,
			/** WMS 已实际办结，QMS 仍待回收同一回执。 */ boolean awaitingQms,
			/** 不能计量的原件缺口，可空。 */ String issue) {
	}

	/** 同一数据库快照的完整期间汇总与分页原件。 */
	record Report(
			/** 实际租户主键。 */ String tenantId,
			/** 实际工厂编码。 */ String factoryCode,
			/** 生效的原仓和其他筛选。 */ Criteria criteria,
			/** 当前页码。 */ int page,
			/** 当前页容量。 */ int size,
			/** 所选期间的原动作数。 */ int count,
			/** 数量尚待原件核对的动作数。 */ int unverified,
			/** 库存已变更而 QMS 尚未回收的动作数。 */ int awaitingQms,
			/** 按冻结单位汇总。 */ List<Total> totals,
			/** 当前页动作详情。 */ List<Row> rows) {
	}
}
