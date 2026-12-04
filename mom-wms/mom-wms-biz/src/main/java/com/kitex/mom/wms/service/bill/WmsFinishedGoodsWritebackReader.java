package com.kitex.mom.wms.service.bill;

import cn.hutool.json.JSONUtil;
import com.kitex.mom.mes.dto.MesFinishedGoodsReceiptReverseEvent;
import com.kitex.mom.wms.dto.WmsFinishedGoodsMesWriteback;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 从已经授权的原收货通知核对红冲事件及其 MES 永久回执，供仓库、PDA 和计划岗位复用。 */
@Service
@RequiredArgsConstructor
public class WmsFinishedGoodsWritebackReader {

	private final NamedParameterJdbcTemplate db;

	/**
	 * 仅查当前页的红冲单号。来源不全时保留仓库已执行事实，单独标记 MES 回写待核。
	 * 工单主键、通知、工厂、租户及收货仓均由调用端从已授权的原单提供。
	 */
	public Map<String, WmsFinishedGoodsMesWriteback> read(Long tenant, String factory, String warehouse,
			Long task, Long notice, Collection<String> numbers) {
		if (numbers.isEmpty()) {
			return Map.of();
		}
		var params = new MapSqlParameterSource().addValue("tenant", tenant).addValue("factory", factory)
				.addValue("warehouse", warehouse).addValue("task", task).addValue("notice", notice)
				.addValue("numbers", numbers);
		Map<String, WmsFinishedGoodsMesWriteback> result = new HashMap<>();
		db.query("""
				SELECT c.id,c.correction_no,c.source_mes_inbound_request_id,c.source_request_fingerprint,c.total_quantity,
				       o.status,o.event_id,o.fingerprint,o.payload_json,o.receipt_json
				FROM mom_wms.wms_in_notice n
				JOIN mom_wms.wms_finished_goods_receipt_correction c ON c.notice_id=n.id
				  AND c.tenant_id=n.tenant_id AND c.factory_code=n.factory_code AND c.del_flag='0'
				  AND c.source_request_fingerprint=COALESCE(n.mes_request_fingerprint,n.source_request_fingerprint)
				  AND n.source_request_id IN (concat('MES_TASK_IN_WMS:',c.source_mes_inbound_request_id),
				                              concat('MES_TASK_IN_WMS_V2:',c.source_mes_inbound_request_id))
				LEFT JOIN mom_wms.wms_finished_goods_receipt_reverse_outbox o ON o.correction_id=c.id
				  AND o.notice_id=n.id AND o.tenant_id=c.tenant_id AND o.factory_code=c.factory_code AND o.del_flag='0'
				  AND o.source_mes_inbound_request_id=c.source_mes_inbound_request_id
				  AND o.event_id=concat('WMS-FG-REVERSE:',c.id)
				WHERE n.tenant_id=:tenant AND n.factory_code=:factory AND n.warehouse_code=:warehouse
				  AND n.id=:notice AND n.document_table='mes_task' AND n.document_id=:task AND n.bill_type='product'
				  AND n.del_flag='0' AND c.status='EXECUTED' AND c.correction_no IN (:numbers)
				""", params, row -> {
			result.put(row.getString("correction_no"), project(row, factory, task, notice));
		});
		return result;
	}

	/** 先核投递载荷与原通知，再将确认数量与整张红冲单核平。一张红冲单可以包含多条实物流。 */
	private WmsFinishedGoodsMesWriteback project(ResultSet row, String factory, Long task, Long notice) throws SQLException {
		String state = row.getString("status");
		if (state == null) {
			return WmsFinishedGoodsMesWriteback.unverified();
		}
		try {
			var event = JSONUtil.toBean(row.getString("payload_json"), MesFinishedGoodsReceiptReverseEvent.class);
			BigDecimal quantity = row.getBigDecimal("total_quantity");
			if (event == null || !Objects.equals(row.getString("fingerprint"), event.calculateFingerprint())
					|| !Objects.equals(event.getFingerprint(), row.getString("fingerprint"))
					|| !Objects.equals(event.getEventId(), row.getString("event_id"))
					|| !Objects.equals(event.getCorrectionId(), row.getLong("id")) || !Objects.equals(notice, event.getWmsNoticeId())
					|| !Objects.equals(factory, event.getFactoryCode()) || quantity == null || quantity.compareTo(event.getReverseQuantity()) != 0
					|| !Objects.equals(event.getSourceMesInboundRequestId(), row.getString("source_mes_inbound_request_id"))
					|| !Objects.equals(event.getSourceRequestFingerprint(), row.getString("source_request_fingerprint"))) {
				return WmsFinishedGoodsMesWriteback.unverified();
			}
			if (Set.of("PENDING", "RETRY", "SENDING", "DEAD").contains(state)) {
				return new WmsFinishedGoodsMesWriteback(state, event.getEventId(), null, null, null);
			}
			if ("DELIVERED".equals(state)) {
				var receipt = JSONUtil.toBean(row.getString("receipt_json"), MesFinishedGoodsReceiptReverseEvent.Receipt.class);
				if (receipt != null && receipt.matches(event) && Objects.equals(task, receipt.getMesTaskId())) {
					return new WmsFinishedGoodsMesWriteback(state, event.getEventId(), receipt.getMesReceiptId().toString(),
							quantity.stripTrailingZeros().toPlainString(), receipt.getAcceptedTime().toString());
				}
			}
		} catch (RuntimeException invalidEvidence) {
			// 历史载荷或回执损坏时仍允许查看原仓实收流水及其余红冲。
			return WmsFinishedGoodsMesWriteback.unverified();
		}
		return WmsFinishedGoodsMesWriteback.unverified();
	}
}
