package com.kitex.mom.mes.dto;

import com.kitex.mom.wms.dto.WmsOutsourceMoveDTO.Proof;
import io.swagger.v3.oas.annotations.media.Schema;

/** 原 APS 委外工序的实物接回、原单与线边入库凭证。 */
public final class MesOutsourceCustodyDTO {

	private MesOutsourceCustodyDTO() {
	}

	/**
	 * @param requestId 本次签收的永久请求号
	 * @param operationCode 真实 MES 委外工序任务号
	 * @param moveId WMS 实际发回单据所用的移动主键
	 * @param siteCode 实物到达的本厂启用线边工位
	 * @param scannedCode 到货原条码，无条码时使用 WMS 发回单号
	 */
	@Schema(description = "委外原实物签收")
	public record Receive(String requestId, String operationCode, String moveId, String siteCode, String scannedCode) {
	}

	/**
	 * @param receiptId 原 MES 签收主键
	 * @param moveId 原 WMS 实际发回移动主键
	 * @param requestId 本次签收的永久请求号
	 * @param stockId 本次签收产生的 MES 线边库存主键
	 * @param flowId 本次签收的实际线边入库流水主键
	 * @param siteCode 实物签收工位
	 * @param siteName 签收时的实际工位名称
	 * @param quantity 实际签收量，与 WMS 本批发回量相同
	 * @param unit 实物冻结的基本单位
	 * @param receivedAt MES 实际签收时间
	 */
	@Schema(description = "委外实物的原签收回执")
	public record Accepted(String receiptId, String moveId, String requestId, String stockId, String flowId,
			String siteCode, String siteName, String quantity, String unit, String receivedAt) {
	}

	/**
	 * @param movement 已核实的 WMS 原出库事实
	 * @param receipt 已签收的 MES 原回执，仍在途时为空
	 */
	public record Row(Proof movement, Accepted receipt) {
	}

	/**
	 * @param code 当前工厂可选择的实际工位编码
	 * @param name 工位名称
	 */
	public record Site(String code, String name) {
	}
}
