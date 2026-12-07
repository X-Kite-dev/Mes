package com.kitex.mom.mes.mapper;

import cn.hutool.core.util.IdUtil;
import cn.hutool.json.JSONUtil;
import com.kitex.mom.mes.dto.MesOutsourceReportSourceDTO.Source;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/** 从同组织、同派工查询实际到件，并调用库存与实际报工共享的原生过账函数。 */
@Repository
@RequiredArgsConstructor
public class MesOutsourceReportInputStore {

	private final JdbcTemplate db;

	/** 适用于累计升级逐节部署。缺少本节时，普通报工可继续使用其现有合同。 */
	public boolean installed() {
		return Boolean.TRUE.equals(db.queryForObject("""
				SELECT pg_catalog.to_regclass('mom_mes.mes_outsource_report_use_521') IS NOT NULL
				""", Boolean.class));
	}

	/** 源库存、报工及原逆向保护全部可用时方可提交。 */
	public boolean ready() {
		boolean exists = Boolean.TRUE.equals(db.queryForObject("""
				SELECT pg_catalog.to_regprocedure('mom_mes.mom_outsource_successor_ready_521()') IS NOT NULL
				""", Boolean.class));
		return exists && Boolean.TRUE.equals(db.queryForObject(
				"SELECT mom_mes.mom_outsource_successor_ready_521()", Boolean.class));
	}

	/** 第 522 节才提供实际单件及流转卡证据，数量模式仍可沿第 521 节执行。 */
	public boolean identityReady() {
		boolean exists = Boolean.TRUE.equals(db.queryForObject("""
				SELECT pg_catalog.to_regprocedure('mom_mes.mom_outsource_successor_ready_522()') IS NOT NULL
				""", Boolean.class));
		return exists && Boolean.TRUE.equals(db.queryForObject(
				"SELECT mom_mes.mom_outsource_successor_ready_522()", Boolean.class));
	}

	/** 当前接收派工正量原件，数据库查询函数同时核原签收和本次实际工位。 */
	public List<Source> sources(MesTaskArrangeEntity arrange, boolean identified) {
		String sql = identified ? """
				SELECT transfer_id, custody_id, predecessor_code, predecessor_name, stock_id, material_code,
				       unit, available_quantity, site_code, scanned_code, batch_no, serial_number, traveler_code
				FROM mom_mes.outsource_report_identity_sources_522(?, ?, ?)
				ORDER BY predecessor_code, transfer_id
				""" : """
				SELECT s.*, NULL::text AS serial_number, NULL::text AS traveler_code
				FROM mom_mes.outsource_report_sources_521(?, ?, ?) s
				ORDER BY predecessor_code, transfer_id
				""";
		return db.query(sql, (row, index) -> new Source(row.getString("transfer_id"), row.getString("custody_id"),
						row.getString("predecessor_code"), row.getString("predecessor_name"), row.getString("stock_id"),
						row.getString("material_code"), row.getString("unit"),
						row.getBigDecimal("available_quantity").stripTrailingZeros().toPlainString(),
						row.getString("site_code"), row.getString("scanned_code"), row.getString("batch_no"),
						row.getString("serial_number"), row.getString("traveler_code")),
				arrange.getTenantId(), arrange.getFactoryCode(), arrange.getId());
	}

	/** 扫描真实委外收货标签可定位到件所在的后继派工，正式候选仍需核本人和工位。 */
	public List<Long> receivedArrangementIds(long tenant, String factory, String scan) {
		return db.queryForList("""
				SELECT DISTINCT d.target_arrange_id
				FROM mom_mes.mes_outsource_transfer_520 d
				JOIN LATERAL (
				    SELECT e.status_after FROM mom_mes.mes_outsource_transfer_520 e
				    WHERE e.transfer_id = d.id
				    ORDER BY e.event_no DESC LIMIT 1
				) latest ON latest.status_after = 'RECEIVED'
				WHERE (d.tenant_id, d.factory_code, d.action, d.scanned_code) = (?, ?, 'DISPATCH', ?)
				""", Long.class, tenant, factory, scan);
	}

	/** 已耗原件可用于恢复同一加工段，只有实际仍可用的原件才能支持新的报工。 */
	public Set<String> consumedPredecessors(MesTaskArrangeEntity arrange) {
		return Set.copyOf(db.queryForList("""
				SELECT DISTINCT c.operation_code
				FROM mom_mes.mes_outsource_report_use_521 u
				JOIN mom_mes.mes_outsource_transfer_520 d ON (d.id, d.tenant_id, d.factory_code)
				    = (u.transfer_id, u.tenant_id, u.factory_code)
				JOIN mom_mes.mes_outsource_custody_518 c ON (c.id, c.tenant_id, c.factory_code)
				    = (d.custody_id, d.tenant_id, d.factory_code)
				WHERE (u.tenant_id, u.factory_code, u.arrange_id, u.action) = (?, ?, ?, 'CONSUME')
				  AND d.target_site_code = ?
				  AND NOT EXISTS (SELECT 1 FROM mom_mes.mes_outsource_report_use_521 r
				    WHERE (r.tenant_id, r.factory_code, r.report_kind, r.report_id, r.transfer_id, r.action)
				        = (u.tenant_id, u.factory_code, u.report_kind, u.report_id, u.transfer_id, 'RESTORE'))
				""", String.class, arrange.getTenantId(), arrange.getFactoryCode(), arrange.getId(),
				arrange.getActualWorksiteCode()));
	}

	/** 原不良复投使用实际已经接受的选择原文，查询历史时无来源仍保持为空。 */
	public List<String> originalSelections(long tenant, String factory, long reportId, String kind) {
		return db.queryForList("""
				SELECT DISTINCT selection_json
				FROM mom_mes.mes_outsource_report_use_521
				WHERE (tenant_id, factory_code, report_id, report_kind, action) = (?, ?, ?, ?, 'CONSUME')
				""", String.class, tenant, factory, reportId, kind);
	}

	/** 查询同一实际良品报工尚未恢复的原转序份额，不以当前批次或剩余库存重选。 */
	public List<String> originalTransfers(long tenant, String factory, long reportId) {
		return db.queryForList("""
				SELECT u.transfer_id::text
				FROM mom_mes.mes_outsource_report_use_521 u
				WHERE (u.tenant_id, u.factory_code, u.report_id, u.report_kind, u.action) = (?, ?, ?, 'GOOD', 'CONSUME')
				  AND NOT EXISTS (SELECT 1 FROM mom_mes.mes_outsource_report_use_521 r
				    WHERE (r.tenant_id, r.factory_code, r.report_kind, r.report_id, r.transfer_id, r.action)
				        = (u.tenant_id, u.factory_code, 'GOOD', u.report_id, u.transfer_id, 'RESTORE'))
				ORDER BY u.transfer_id
				""", String.class, tenant, factory, reportId);
	}

	/** 原报工和库存流水在同一数据库事务。过账函数按原报告的数量、单位及组织复核。 */
	public void consume(MesTaskArrangeEntity arrange, long reportId, String kind, String selectionJson,
			List<String> transferIds, long actorId, String actorCode) {
		boolean posted = Boolean.TRUE.equals(db.queryForObject("""
				SELECT mom_mes.post_outsource_report_521(?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?)
				""", Boolean.class, arrange.getTenantId(), arrange.getFactoryCode(), arrange.getId(), kind, reportId,
				selectionJson, effects(transferIds), actorId, actorCode));
		require(posted, "未能过账已选择的委外原件，整次报工回滚");
	}

	/** 由原异岗申请授权，按真实子请求将原报工全部物料份额各归到原库存行。 */
	public void restore(long tenant, String factory, long reportId, long reviewId, String reverseChild,
			List<String> transferIds, long reviewerId, String reviewerCode) {
		boolean restored = Boolean.TRUE.equals(db.queryForObject("""
				SELECT mom_mes.restore_outsource_report_521(?, ?, ?, ?, ?, ?::jsonb, ?, ?)
				""", Boolean.class, tenant, factory, reportId, reviewId, reverseChild, effects(transferIds),
				reviewerId, reviewerCode));
		require(restored, "原委外份额恢复失败，整次报工冲销回滚");
	}

	private String effects(List<String> transferIds) {
		return JSONUtil.toJsonStr(transferIds.stream().map(transfer -> Map.of("transferId", transfer,
				"eventId", Long.toString(IdUtil.getSnowflakeNextId()),
				"flowId", Long.toString(IdUtil.getSnowflakeNextId()))).toList());
	}
}
