package com.kitex.mom.mes.dto;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.OffsetDateTime;

/** 车间按质检返工申请接收一件已锁定的实物，保留最初接收与退回的原件。 */
public final class MesPieceCustody {

	private MesPieceCustody() {
	}

	/**
	 * @param tenantId 质检申请的租户
	 * @param factoryCode 质检申请的实际工厂
	 * @param applicationId 质检申请主键，同时是 MES 交接凭证的唯一编号
	 * @param requestId 质检申请的原请求号
	 * @param canonical 本次现场核对的规范单件码
	 */
	public record Key(Long tenantId, String factoryCode, Long applicationId, String requestId, String canonical) {
	}

	/**
	 * @param key 本次接件身份
	 * @param query 原质量判定事件及报检来源
	 * @param proof 质检申请引用的报工、过站及计划版本
	 * @param stock 质检申请时核实的库存行、线边仓及工位
	 */
	public record Delivery(Key key, MesReworkPieceSource.StockQuery query, MesReworkPieceSource.Proof proof,
			MesReworkPieceSource.Stock stock) {
	}

	/**
	 * @param applicationId 原申请号
	 * @param requestId 原请求号
	 * @param tenantId 交接租户
	 * @param factoryCode 实际工厂
	 * @param canonical 交接的规范单件码
	 * @param reportId 该件原报工
	 * @param stockId 接收时占用的线边库存行
	 * @param issueNo 本件来源计划
	 * @param receiverId 首次接件人
	 * @param receivedAt 数据库记录的接件时间
	 * @param returnedBy 退回实物的车间人员，保管中为空
	 * @param returnedAt 数据库记录的退回时间，保管中为空
	 */
	public record Receipt(String applicationId, String requestId, String tenantId, String factoryCode,
			String canonical, String reportId, String stockId, String issueNo, String receiverId,
			@JsonFormat(shape = JsonFormat.Shape.STRING) OffsetDateTime receivedAt, String returnedBy,
			@JsonFormat(shape = JsonFormat.Shape.STRING) OffsetDateTime returnedAt) {
	}
}
