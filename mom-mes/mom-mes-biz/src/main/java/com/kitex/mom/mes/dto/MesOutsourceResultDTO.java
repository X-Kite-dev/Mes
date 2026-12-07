package com.kitex.mom.mes.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 委外原签收的生产实绩、冲销申请及异岗决定。主键和精确数量按文本传输。 */
public final class MesOutsourceResultDTO {

	private MesOutsourceResultDTO() {
	}

	/** 不可变实绩动作。仅确认和批准冲销影响原工序有效完成量。 */
	public enum Action {
		CONFIRM, APPLY, APPROVE, REJECT, WITHDRAW
	}

	/**
	 * @param requestId 本次动作的稳定请求号，同号恢复使用原正文
	 * @param operationCode 当前工厂的原委外工序任务号
	 * @param custodyId 实际 MES 签收主键，本次申请及复核沿原值
	 * @param action 确认、提交冲销、批准、驳回或撤回
	 * @param originalId 冲销所对应的原确认主键，确认时为空
	 * @param applicationId 冲销决定或撤回所对应的原申请主键，其他动作为空
	 * @param scannedCode 现场原条码，无条码时为本次 WMS 出库单号，仅确认传入
	 * @param reason 冲销申请、决定或撤回的实际原因，确认时为空
	 */
	@Schema(description = "按原签收办理委外生产实绩")
	public record Command(String requestId, String operationCode, String custodyId, Action action,
			String originalId, String applicationId, String scannedCode, String reason) {
	}

	/** 原号返回实际凭证，或此前已永久封存的未受理结果。 */
	public sealed interface Reply permits Entry, Closed {
	}

	/**
	 * @param id 本次实际动作主键
	 * @param requestId 本次动作的永久请求号
	 * @param custodyId 原 MES 签收主键
	 * @param originalId 原确认主键，确认动作为空
	 * @param applicationId 原冲销申请主键，确认和申请动作为空
	 * @param action 该条凭证的实际业务动作
	 * @param actor 办理时的实名账号
	 * @param recordedAt MES 实际记账时间，工厂业务时间
	 * @param quantity 关联的原签收数量，按原基本单位
	 * @param unit 随原签收冻结的基本单位
	 * @param netBefore 动作前原工序有效实绩，按原基本单位
	 * @param netAfter 动作后原工序有效实绩，按原基本单位
	 * @param operationStatus 动作后的实际工序状态
	 * @param reason 实际申请或处理原因，确认动作为空
	 */
	@Schema(description = "委外实绩或冲销的原始凭证")
	@JsonInclude(JsonInclude.Include.ALWAYS)
	public record Entry(String id, String requestId, String custodyId, String originalId, String applicationId,
			Action action, String actor, String recordedAt, String quantity, String unit,
			String netBefore, String netAfter, String operationStatus, String reason) implements Reply {
	}

	/**
	 * @param status CLOSED_UNACCEPTED 表示原号已永久封存，原动作没有记账
	 * @param requestId 已封存的原请求号
	 * @param operationCode 封存所属原委外工序
	 * @param custodyId 申请时选择的实际签收主键
	 * @param action 本次未受理的原动作
	 * @param message 可向原办理人展示的业务拒绝原因
	 */
	@Schema(description = "委外实绩原号的永久未受理回执")
	public record Closed(String status, String requestId, String operationCode, String custodyId, Action action,
			String message) implements Reply {
	}

	/**
	 * @param operationCode 同一工单的真实直接后继任务号
	 * @param routeName 后继工序名称
	 * @param nodeCode 冻结工艺路线稳定节点身份
	 */
	public record Successor(String operationCode, String routeName, String nodeCode) {
	}

	/**
	 * @param plannedQuantity 当前实际工序原下达数量
	 * @param completedQuantity 当前实际工序的有效完成量
	 * @param unit 原实绩凭证的统一基本单位，尚无委外实绩时为空
	 * @param operationStatus 当前实际工序状态
	 * @param successors 实际冻结直接后继，末序为空
	 * @param events 原工序下的完整业务动作及有效数量变化
	 */
	@JsonInclude(JsonInclude.Include.ALWAYS)
	public record Board(String plannedQuantity, String completedQuantity, String unit, String operationStatus,
			List<Successor> successors, List<Entry> events) {
	}
}
