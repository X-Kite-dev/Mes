package com.kitex.mom.mes.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 委外原件在原工序与冻结后继之间的发出、签收和原路退回合同。 */
public final class MesOutsourceTransferDTO {

	private MesOutsourceTransferDTO() {
	}

	/** 实际办理动作。签收和退回沿已经发出的同一份实物。 */
	public enum Action {
		DISPATCH, RECEIVE, START_RETURN, RECEIVE_RETURN
	}

	/** 后端锁内确认的实物位置状态。 */
	public enum TransferStatus {
		TRANSIT, RECEIVED, RETURN_TRANSIT, RETURNED
	}

	/** 原工序的一次读取结果。所有行都属于请求上下文的实际工厂。 */
	@Schema(description = "委外实物转序工作台")
	public record Board(
			/** 本工序仍有效的已确认原件。 */
			List<Original> originals,
			/** 当下可选的直接后继派工及工位。 */
			List<Target> targets,
			/** 已发生的转序凭证，原退回后的记录仍保留。 */
			List<Entry> events) {
	}

	/** 可查看的原件数量、签收点和执行限制。实际提交时复核冻结转移条件。 */
	@JsonInclude(JsonInclude.Include.ALWAYS)
	public record Original(
			/** 原委外实绩确认的主键。 */
			String resultId,
			/** 原实际签收的主键。 */
			String custodyId,
			/** 本次实际签收的完整数量。 */
			String quantity,
			/** 原签收的基本单位。 */
			String unit,
			/** 发出及退回签收点的工位编码。 */
			String siteCode,
			/** 原工位办理时保留的名称。 */
			String siteName,
			/** 原实物码，无码时为原仓库实际出库号。 */
			String scanLabel,
			/** 原件在车间实际签收的时间。 */
			String receivedAt,
			/** 原件是否可选择发出；锁内复核原单、数量和时点。 */
			boolean canDispatch,
			/** 不能选择发出时的原因。 */
			String blockedReason) {
	}

	/** 目标候选从同一张工单的实际冻结图和本地派工取得。 */
	public record Target(
			/** 本地实际派工主键。 */
			String arrangeId,
			/** 现场可查的派工号。 */
			String arrangeCode,
			/** 后继实际工序任务号。 */
			String operationCode,
			/** 后继工序名称。 */
			String operationName,
			/** 同一路线内的稳定后继节点。 */
			String nodeCode,
			/** 当前启用且符合派工设置的可选实际工位。 */
			List<Site> sites) {
	}

	/** 后继实际工厂模型中的工位选项。 */
	public record Site(
			/** 当前工厂内唯一的启用工位编码。 */
			String code,
			/** 现场显示名称。 */
			String name) {
	}

	/** 一次实名现场办理的原文。目标工作及数量以原始证据派生。 */
	@Schema(description = "沿原件办理委外实物转序")
	public record Command(
			/** 首次提交与恢复重试共用的原请求号。 */
			String requestId,
			/** 原实际委外工序号。 */
			String operationCode,
			/** 原已确认实绩主键。 */
			String resultId,
			/** 首次发出为空，余下动作沿原发出的主键。 */
			String transferId,
			/** 当前真实业务动作。 */
			Action action,
			/** 仅发出时选择实际目标派工。 */
			String targetArrangeId,
			/** 仅发出时选择当前有效接收工位。 */
			String targetSiteCode,
			/** 现场办理时复扫原实物或原仓库出库号。 */
			String scannedCode,
			/** 到件或退回签收时扫描现场实际工位，其他动作为空。 */
			String observedSiteCode,
			/** 仅实际发起退回时填写现场原因。 */
			String reason) {
	}

	/** 原请求的处理结果。 */
	public sealed interface Reply permits Entry, Closed {
	}

	/** 一次写入成功的原始凭证，各动作数量按原签收的基本单位。 */
	@Schema(description = "实际转序或退回原始凭证")
	@JsonInclude(JsonInclude.Include.ALWAYS)
	public record Entry(
			/** 本次动作主键。 */
			String id,
			/** 本次动作的永久原号。 */
			String requestId,
			/** 同一原委外实绩确认主键。 */
			String resultId,
			/** 最初车间签收主键。 */
			String custodyId,
			/** 本次流转的原发出动作主键。 */
			String transferId,
			/** 本行记录的实际动作。 */
			Action action,
			/** 本动作提交后的当时位置状态。 */
			TransferStatus status,
			/** 实际接收派工主键。 */
			String arrangeId,
			/** 实际接收派工号。 */
			String arrangeCode,
			/** 原后继实际工序号。 */
			String targetOperationCode,
			/** 原后继稳定路线节点。 */
			String targetNodeCode,
			/** 发出时选择的实际目标工位编码。 */
			String targetSiteCode,
			/** 发出时保留的实际目标工位名称。 */
			String targetSiteName,
			/** 签收人现场扫描的目标或原工位，其他动作为空。 */
			String observedSiteCode,
			/** 同一原件的实际库存行主键。 */
			String stockId,
			/** 本动作实际出入库流水，未发生库内变化时为空。 */
			String flowId,
			/** 实际办理账号。 */
			String actor,
			/** 本次交接的原件数量。 */
			String quantity,
			/** 实物基本单位。 */
			String unit,
			/** 开始退回的实际原因，其他动作为空。 */
			String reason,
			/** 原现场动作入账时间。 */
			String recordedAt) implements Reply {
	}

	/** 原请求已确定未成交并封存。重试原号返回同一答复。 */
	@Schema(description = "委外实物转序原号的永久未成交回执")
	public record Closed(
			/** 固定状态 CLOSED_UNACCEPTED。 */
			String status,
			/** 已封存的原请求号。 */
			String requestId,
			/** 原委外实际工序号。 */
			String operationCode,
			/** 所选原委外实绩主键。 */
			String resultId,
			/** 本次未成交的实际动作。 */
			Action action,
			/** 业务守卫返回的确定拒绝原因。 */
			String message) implements Reply {
	}
}
