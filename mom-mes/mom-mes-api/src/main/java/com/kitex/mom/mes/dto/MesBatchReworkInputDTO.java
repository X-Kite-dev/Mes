package com.kitex.mom.mes.dto;

import java.util.List;

/** 正式批返工工单按已判退原件办理实物接收和退回。 */
public final class MesBatchReworkInputDTO {

	private MesBatchReworkInputDTO() {
	}

	/** 返工实物保管状态。 */
	public enum State {
		/** 原判退库存已绑定草稿，尚无工单接件。 */
		READY,
		/** 工单已办理现场实物点收，原判退库存继续隔离。 */
		RECEIVED,
		/** 本轮工单接件已退回，原判退保管状态继续生效。 */
		RETURNED
	}

	/** 每次实物交接执行的明确动作。 */
	public enum Operation {
		/** 工单现场接收全部冻结的判退实物。 */
		RECEIVE,
		/** 工单按冻结原件全部退回本轮接收。 */
		RETURN
	}

	/**
	 * 现场点交命令。重复提交保留首次动作号、版本和全部现场凭证。
	 * @param actionId 本次接收或退回的 UUID
	 * @param expectedVersion 提交前观察到的原回执版本文本，首次办理为 0
	 * @param operation 接收或退回
	 * @param checks 逐笔判退结果库存的数量及现场凭证
	 */
	public record Command(String actionId, String expectedVersion, Operation operation, List<Check> checks) {
	}

	/**
	 * 一笔判退结果库存的现场核对记录。
	 * @param stockId 实际已判退的结果库存主键文本
	 * @param quantity 本次实收或实退的正整数数量文本，按原检验计量单位
	 * @param evidence 扫描的实物标签或实际批次凭证
	 */
	public record Check(String stockId, String quantity, String evidence) {
	}

	/**
	 * 工单冻结的一笔判退原件。可沿结果库存反查实际原报工及此前判退。
	 * @param stockId 实际已判退的结果库存主键文本
	 * @param originalStockId 判退前的原库存主键文本，整行判退时与结果库存相同
	 * @param reportId 判退实物对应的原报工主键文本
	 * @param quantity 该笔获批的正整数数量文本，按冻结计量单位
	 * @param unit 该笔判退原件所用的计量单位
	 * @param warehouseCode 判退库存登记的实际线边仓编码，未登记时为空
	 * @param siteCode 判退库存登记的实际工位编码，未登记时为空
	 * @param physicalLocationCode 判退库存已确认的实际位置编码，未确认时为空
	 * @param verificationMode 使用实物标签或有效批次凭证执行点交
	 * @param verificationCode 使用实物标签时要求扫描的原码，批次凭证模式为空
	 */
	public record Line(String stockId, String originalStockId, String reportId, String quantity, String unit,
			String warehouseCode, String siteCode, String physicalLocationCode,
			MesBatchReworkCustodyDTO.VerificationMode verificationMode, String verificationCode) {
	}

	/**
	 * 返回指定返工工单的当前保管事实，或按动作号返回某笔不可变实际交接。
	 * @param tenantId 当前真实租户主键文本
	 * @param factoryCode 当前授权工厂编码
	 * @param workOrderId 批返工工单主键文本
	 * @param workOrderCode 批返工单号
	 * @param requestId QMS 提交的永久批返工建单请求号
	 * @param basisId QMS 独立复核的批返工依据 UUID
	 * @param taskId 原 QMS 工序检验任务主键文本
	 * @param state 此次查询或交接确认的工单实物保管状态
	 * @param version 原件交接版本文本，待接件为 0
	 * @param unit 批返工全部判退原件的原检验计量单位
	 * @param quantity 全部冻结原件合计数量文本，按所列原单位
	 * @param lines 组成该笔批返工的判退库存原件
	 * @param actionId 本次接收或退回动作 UUID，待接件时为空
	 * @param actionBy 办理本次接收或退回的真实操作人主键文本，待接件时为空
	 * @param actionAt 本次接收或退回的业务时间，待接件时为空
	 * @param checks 本次动作保存的数量和现场证据，待接件时为空
	 */
	public record View(String tenantId, String factoryCode, String workOrderId, String workOrderCode, String requestId,
			String basisId, String taskId, State state, String version, String unit, String quantity, List<Line> lines,
			String actionId, String actionBy, String actionAt, List<Check> checks) {
	}
}
