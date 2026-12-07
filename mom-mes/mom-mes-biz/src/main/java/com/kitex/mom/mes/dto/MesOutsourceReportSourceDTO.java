package com.kitex.mom.mes.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 后继派工报工时可用的实际委外签收原件。主键和数量均使用无损文本。 */
public final class MesOutsourceReportSourceDTO {

	private MesOutsourceReportSourceDTO() {
	}

	/**
	 * @param required 实际直接前序中存在外协工序时，报工须选择原件
	 * @param supported 已部署且当前冻结模式可使用委外到件
	 * @param reason 尚未取得来源或不可执行的业务原因
	 * @param sources 当前实际派工和接收工位的可选原库存
	 */
	@Schema(description = "后继派工的委外报工来源")
	@JsonInclude(JsonInclude.Include.ALWAYS)
	public record Board(boolean required, boolean supported, String reason, List<Source> sources) {
	}

	/**
	 * @param transferId 本轮实物发出主键，选择时沿该号查同一实际签收
	 * @param custodyId 委外回货最初的车间签收主键
	 * @param predecessorCode 所属实际委外前序的工序任务号
	 * @param predecessorName 前序工序显示名称
	 * @param stockId 保留实物身份的原线边库存行主键
	 * @param materialCode 原件产品编码
	 * @param unit 实际签收时冻结的基本单位
	 * @param availableQuantity 查询时刻同一库存行尚可耗用的原件数量
	 * @param siteCode 已实际到件并与后继派工一致的工位编码
	 * @param scannedCode 实物复扫凭证，无独立标识时沿用原仓库出库号
	 * @param batchNo 实物原批次，未管理批次时为空
	 * @param serialNumber 原委外实收、车间签收和线边原库存共同证明的规范单件码
	 * @param travelerCode 委外实收按本工单的原流转卡实际扫码时返回的规范卡码
	 */
	@JsonInclude(JsonInclude.Include.ALWAYS)
	public record Source(String transferId, String custodyId, String predecessorCode, String predecessorName,
			String stockId, String materialCode, String unit, String availableQuantity, String siteCode,
			String scannedCode, String batchNo, String serialNumber, String travelerCode) {
	}
}
