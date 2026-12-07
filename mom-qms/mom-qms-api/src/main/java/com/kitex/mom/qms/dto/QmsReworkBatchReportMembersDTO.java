package com.kitex.mom.qms.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/** 批返工完工原件及所包含的合格报工份额，只用于回读历史完工来源。 */
public final class QmsReworkBatchReportMembersDTO {

	private QmsReworkBatchReportMembersDTO() {
	}

	/** 完工成员证据的可读取状态。 */
	public enum Availability {
		/** 所有完工成员和原量已核实。 */
		VERIFIED,
		/** 已找到原完工，成员或原量凭证仍待核。 */
		PENDING,
		/** 当前组织没有对应的原件或查询尚未安装。 */
		UNAVAILABLE
	}

	/** 已核实的完工成员取证来源。 */
	public enum CaptureBasis {
		/** 完工事务原样固定的报工、结果库存及入库流水。 */
		COMPLETION_FROZEN,
		/** 按原完工和历史报工出生凭证回核，未留存完工时的库存成员。 */
		HISTORICAL_WITNESSES
	}

	/**
	 * 一份批返工完工原件和当前页的成员。
	 * @param tenantId 已授权的实际租户主键文本
	 * @param factoryCode 已授权的实际工厂编码
	 * @param taskId 实际返工工单主键文本
	 * @param requestId 原完工请求号
	 * @param availability 成员凭证的可读取状态
	 * @param issue 待核或不可读取的原因，确认后为空
	 * @param outboxId 可关联的原完工发送主键文本
	 * @param completionEventId 可关联的末序实际完工事件主键文本
	 * @param happenedAt 末序完工的本地业务时刻
	 * @param workOrderCode 原返工工单编码
	 * @param operationCode 原返工末序的实际工序任务编码
	 * @param materialCode 原返工产出物料编码
	 * @param sourceInspectionTaskId 原检验任务主键文本
	 * @param unit 核实的原报工计量单位
	 * @param quantity 核实的原完工总量，按原单位以文本返回
	 * @param membershipHash 已核实的全量原件成员摘要
	 * @param total 已核实成员总笔数
	 * @param page 当前页码，从 1 起算
	 * @param size 当前每页最多返回的成员笔数
	 * @param members 当前页完整原件，待核或不可读取时为空
	 * @param captureBasis 已核实成员的取证来源，待核或不可读取时为空
	 */
	public record View(String tenantId, String factoryCode, String taskId, String requestId, Availability availability,
				String issue, String outboxId, String completionEventId, String happenedAt, String workOrderCode,
				String operationCode, String materialCode, String sourceInspectionTaskId, String unit, String quantity,
				String membershipHash, Integer total, int page, int size, List<Member> members,
				@JsonInclude(JsonInclude.Include.NON_NULL) CaptureBasis captureBasis) {
	}

	/**
	 * 纳入原完工总量的一笔合格报工。
	 * @param reportId 原报工主键文本
	 * @param birthId 报工首次写入凭证的主键文本
	 * @param arrangeCode 受理报工的实际派工编码
	 * @param acceptedAt 原报工受理的本地业务时刻
	 * @param requestId 原报工请求号
	 * @param quantity 原报工份额，按本次完工原单位以文本返回
	 * @param reportMode 完工时留存的原报工对象模式，历史回核为空
	 * @param stockId 完工时留存的同组织结果库存主键文本，历史回核为空
	 * @param flowId 完工时留存的同组织产出入库流水主键文本，历史回核为空
	 */
	public record Member(String reportId, String birthId, String arrangeCode, String acceptedAt, String requestId,
				String quantity, @JsonInclude(JsonInclude.Include.NON_NULL) String reportMode,
				@JsonInclude(JsonInclude.Include.NON_NULL) String stockId, @JsonInclude(JsonInclude.Include.NON_NULL) String flowId) {
	}
}
