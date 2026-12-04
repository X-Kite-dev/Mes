package com.kitex.mom.wms.service.inNotice;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantBroker;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.component.PermissionService;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.api.feign.RemoteMesUnreceivedNoticeService;
import com.kitex.mom.mes.dto.MesUnreceivedNoticeVoid;
import com.kitex.mom.wms.entity.WmsInNoticeEntity;
import com.kitex.mom.wms.service.WmsMobileWarehouseAccess;
import com.kitex.mom.wms.service.bill.WmsBillPermissionProofs;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

/** 未登记成品通知在原行冻结仓管员和重投边界，以通知主键交付 MES，无库存动作。 */
@Service
@RequiredArgsConstructor
@Slf4j
public class WmsUnreceivedNoticeVoidService {

	private final WmsMobileWarehouseAccess access;
	private final PermissionService permissions;
	private final WmsBillPermissionProofs proofs;
	private final RemoteMesUnreceivedNoticeService mes;
	private final JdbcTemplate db;

	/** 所有入库通知入口按真实原单核当前操作人员及仓库作废授权。 */
	public void authorize(WmsInNoticeEntity origin) {
		access.requireFactory(true);
		require(Objects.equals(origin.getTenantId(), TenantContextHolder.getTenantId())
				&& Objects.equals(origin.getFactoryCode(), FactoryContextHolder.getFactoryCode())
				&& origin.getWarehouseCode() != null && !origin.getWarehouseCode().isBlank(),
				"作废通知不属于当前租户、工厂或仓库");
		String base = "wms_notice_del_product";
		var candidates = List.of(base, base + "_" + origin.getWarehouseCode()).stream()
				.filter(permission -> permissions.hasPermission(permission))
				.map(permission -> new WmsBillPermissionProofs.Check("in_notice_product", "del",
						origin.getWarehouseCode(), permission)).toList();
		proofs.prefetch(candidates);
		require(candidates.stream().anyMatch(check -> proofs.hasProof(check.family(), check.action(),
				check.warehouseCode(), check.permission())), "当前仓库缺少成品通知作废权限");
	}

	/** 须已持有原通知锁且核过关联入库单。更新状态与登记待发事实同一行同一事务。 */
	@Transactional(propagation = Propagation.MANDATORY)
	public void freeze(WmsInNoticeEntity origin) {
		int changed = db.update("""
				UPDATE mom_wms.wms_in_notice n
				SET state='3', mes_void_actor=?, mes_void_time=localtimestamp, mes_void_next=localtimestamp
				WHERE id=? AND tenant_id=? AND factory_code=? AND del_flag='0' AND state='0'
				  AND bill_type='product' AND document_table='mes_task' AND document_id>0
				  AND all_in_num=0 AND notice_in_num>0 AND all_not_in_num=notice_in_num
				  AND mes_request_fingerprint ~ '^[a-f0-9]{64}$'
				  AND source_request_id ~ '^MES_TASK_IN_WMS(_V2)?:.+$'
				  AND NOT EXISTS (SELECT 1 FROM mom_wms.wms_in_bill b WHERE b.notice_id=n.id)
				  AND NOT EXISTS (
				      SELECT 1 FROM mom_wms.wms_inout_flow f
				      WHERE f.tenant_id=n.tenant_id AND f.factory_code=n.factory_code
				        AND f.source_mes_inbound_request_id=substr(n.source_request_id,strpos(n.source_request_id,':')+1)
				  )
				  AND NOT EXISTS (
				      SELECT 1 FROM mom_wms.wms_live_stock s
				      WHERE s.tenant_id=n.tenant_id AND s.factory_code=n.factory_code
				        AND s.source_mes_inbound_request_id=substr(n.source_request_id,strpos(n.source_request_id,':')+1)
				  )
				""", SecurityUtils.getUser().getId(), origin.getId(), origin.getTenantId(), origin.getFactoryCode());
		require(changed == 1, "请核对原申请指纹、未登记数量及既有入库单、库存和流水");
	}

	/** Web 作废事务提交后立即投递；后台也由此入口重投，MES 仅在原计划全部确认后返回回执。 */
	@Transactional(propagation = Propagation.NEVER)
	public String dispatch(Long id) {
		Long tenant = TenantContextHolder.getTenantId();
		String factory = FactoryContextHolder.getFactoryCode();
		var originals = db.query("""
				SELECT document_id, warehouse_code, source_request_id, mes_request_fingerprint,
				       notice_in_num, mes_void_receipt_id
				FROM mom_wms.wms_in_notice
				WHERE id=? AND tenant_id=? AND factory_code=? AND state='3' AND del_flag='0' AND mes_void_actor IS NOT NULL
				""", (r, i) -> {
			String source = r.getString("source_request_id");
			var event = new MesUnreceivedNoticeVoid(id, tenant, factory, r.getLong("document_id"),
					r.getString("warehouse_code"), source.substring(source.indexOf(':') + 1),
					r.getString("mes_request_fingerprint"), BigDecimal.valueOf(r.getDouble("notice_in_num")));
			return new Original(event, r.getObject("mes_void_receipt_id") != null);
		}, id, tenant, factory);
		if (originals.isEmpty()) {
			return null;
		}
		var original = originals.get(0);
		if (original.confirmed()) {
			return "CONFIRMED";
		}
		try {
			R<MesUnreceivedNoticeVoid.Receipt> response = mes.receive(original.event());
			var ack = response == null ? null : response.getData();
			require(response != null && response.isOk() && ack != null && ack.receiptId() != null
					&& ack.receiptId() > 0 && original.event().equals(ack.original()), "MES 未确认本张作废通知");
			require(db.update("""
					UPDATE mom_wms.wms_in_notice SET mes_void_receipt_id=?, mes_void_next=NULL
					WHERE id=? AND tenant_id=? AND factory_code=? AND mes_void_actor IS NOT NULL
					  AND (mes_void_receipt_id IS NULL OR mes_void_receipt_id=?)
					""", ack.receiptId(), id, tenant, factory, ack.receiptId()) == 1, "作废通知未保存 MES 回执");
			return "CONFIRMED";
		} catch (RuntimeException error) {
			// WMS 作废已经提交，未知结果保留原通知，下次沿相同号取得回执。
			log.warn("成品作废回写待确认，工厂={}，通知={}", factory, id, error);
			return "PENDING";
		}
	}

	/** 沿既有成品回写任务恢复断线或重启后的待发原单，领取不会占用网络调用期间的行锁。 */
	public void processDue() {
		var batch = db.query("""
				WITH due AS (
				    SELECT id FROM mom_wms.wms_in_notice
				    WHERE mes_void_next<=localtimestamp AND del_flag='0'
				    ORDER BY mes_void_next,id LIMIT 50 FOR UPDATE SKIP LOCKED
				)
				UPDATE mom_wms.wms_in_notice n SET mes_void_next=localtimestamp+interval '5 minutes'
				FROM due WHERE n.id=due.id RETURNING n.id,n.tenant_id,n.factory_code
				""", (r, i) -> new Due(r.getLong("id"), r.getLong("tenant_id"), r.getString("factory_code")));
		for (Due item : batch) {
			String previous = FactoryContextHolder.getFactoryCode();
			try {
				FactoryContextHolder.setFactoryCode(item.factory());
				TenantBroker.runAs(item.tenant(), ignored -> dispatch(item.id()));
			} catch (RuntimeException error) {
				log.warn("成品作废通知待重投，通知={}", item.id(), error);
			} finally {
				FactoryContextHolder.setFactoryCode(previous);
			}
		}
	}

	private record Original(MesUnreceivedNoticeVoid event, boolean confirmed) {
	}

	private record Due(Long id, Long tenant, String factory) {
	}

	private void require(boolean valid, String message) {
		if (!valid) {
			throw new CheckedException(message);
		}
	}
}
