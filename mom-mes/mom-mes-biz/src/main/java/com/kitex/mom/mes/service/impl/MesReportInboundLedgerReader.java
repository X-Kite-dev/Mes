package com.kitex.mom.mes.service.impl;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.dto.MesReportInboundLedger;
import com.kitex.mom.mes.enums.ReportModeEnum;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;

/** 车间按原报工查各次成品入库占用。从永久分配行读历史，仓库实收另按原通知取证。 */
@Service
@RequiredArgsConstructor
public class MesReportInboundLedgerReader {

	private static final int PAGE_SIZE = 20;
	private static final String DETAILS = """
			FROM mom_mes.mes_task_in_wms_receipt_detail d
			WHERE d.tenant_id=:tenant AND d.factory_code=:factory AND d.report_id=:report AND d.del_flag='0'
			""";

	private final NamedParameterJdbcTemplate db;
	private final MesActualFactoryAccessService access;

	/** 组织内唯一原报工与工单是查询入口。旧数据归属不清时保留分配行并说明原因。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public MesReportInboundLedger read(Long reportId, int page) {
		String factory = access.require("read");
		Long tenant = TenantContextHolder.getTenantId();
		if (tenant == null || tenant <= 0 || reportId == null || reportId <= 0 || page < 1) {
			throw new CheckedException("请选择当前工厂的原报工并核对页码");
		}
		var params = new MapSqlParameterSource("tenant", tenant).addValue("factory", factory)
				.addValue("report", reportId).addValue("offset", (page - 1L) * PAGE_SIZE);
		// 旧报工缺模式时，只采信同组织、同工单、同工序下唯一原派工的冻结模式。
		var origins = db.query("""
				SELECT t.id,r.task_code,r.produce_task_code,r.arrange_code,r.request_id,r.report_unit,
				       COALESCE(NULLIF(TRIM(r.report_mode), ''), (
				           SELECT CASE WHEN COUNT(*)=1
				                       THEN COALESCE(NULLIF(TRIM(MAX(a.report_mode)), ''), MAX(a.route_type)) END
				           FROM mom_mes.mes_task_arrange a
				           WHERE a.tenant_id=r.tenant_id AND a.factory_code=r.factory_code AND a.task_code=r.task_code
				             AND a.produce_task_code=r.produce_task_code AND a.code=r.arrange_code AND a.del_flag='0'
				       )) AS report_mode
				FROM mom_mes.mes_task_report r
				JOIN mom_mes.mes_task t ON t.tenant_id=r.tenant_id AND t.factory_code=r.factory_code
				 AND t.code=r.task_code AND t.del_flag='0'
				WHERE r.id=:report AND r.tenant_id=:tenant AND r.factory_code=:factory AND r.del_flag='0'
				LIMIT 2
				""", params, (r, i) -> new Origin(r.getLong("id"), r.getString("task_code"), r.getString("produce_task_code"),
						r.getString("arrange_code"), r.getString("request_id"), r.getString("report_unit"), r.getString("report_mode")));
		if (origins.size() != 1) {
			throw new CheckedException("当前工厂未找到唯一原报工与生产工单");
		}
		var origin = origins.get(0);
		params.addValue("taskId", origin.id()).addValue("task", origin.task())
				.addValue("procedure", origin.procedure()).addValue("arrange", origin.arrange())
				.addValue("reportRequest", origin.request(), java.sql.Types.VARCHAR);
		long total = db.queryForObject("SELECT count(*) " + DETAILS, params, Long.class);
		// 先对原行分页，再逐行核不可变负向账。全额释放的行仍可沿原申请回查。
		var entries = db.query("WITH original AS (SELECT d.* " + DETAILS + """
				 ORDER BY d.id DESC LIMIT 20 OFFSET :offset)
				SELECT d.id, d.allocated_quantity, r.request_id, r.request_fingerprint,
				       d.task_code=:task AND d.produce_task_code=:procedure AND d.arrange_code=:arrange
				         AND d.report_request_id IS NOT DISTINCT FROM :reportRequest AS matches_report,
				       CASE WHEN r.void_notice_id IS NOT NULL THEN d.allocated_quantity
				           ELSE COALESCE(back.released,0) END AS released,
				       COALESCE(back.invalid,0) + CASE WHEN r.void_notice_id IS NOT NULL
				           AND back.released IS NOT NULL THEN 1 ELSE 0 END AS invalid
				FROM original d
				LEFT JOIN mom_mes.mes_task_in_wms_receipt r ON r.id=d.receipt_id AND r.tenant_id=d.tenant_id
				 AND r.factory_code=d.factory_code AND r.mes_task_id=:taskId AND r.mes_task_code=:task AND r.del_flag='0'
				LEFT JOIN LATERAL (
				    SELECT SUM(x.reversed_quantity) AS released,
				           COUNT(*) FILTER (WHERE x.receipt_id IS DISTINCT FROM d.receipt_id
				              OR x.report_id IS DISTINCT FROM d.report_id OR x.reversed_quantity IS NULL
				              OR x.reversed_quantity<=0 OR i.id IS NULL) AS invalid
				    FROM mom_mes.mes_task_in_wms_receipt_reverse_detail x
				    LEFT JOIN mom_mes.mes_finished_goods_receipt_reverse_inbox i ON i.id=x.inbox_id
				     AND i.tenant_id=x.tenant_id AND i.factory_code=x.factory_code AND i.del_flag='0'
				     AND i.mes_receipt_id=d.receipt_id AND i.mes_task_id=:taskId
				     AND i.source_mes_inbound_request_id=r.request_id
				    WHERE x.receipt_detail_id=d.id AND x.tenant_id=d.tenant_id
				      AND x.factory_code=d.factory_code AND x.del_flag='0'
				) back ON true
				ORDER BY d.id DESC
				""", params, (r, i) -> entry(r));
		return new MesReportInboundLedger(tenant.toString(), factory, Long.toString(origin.id()), reportId.toString(),
				origin.unit(), page, total, entries, canonicalMode(origin.reportMode()));
	}

	/** 原报工、申请和负向回执分别核对；负向账异常时仍允许到已核实的原通知查实收。 */
	private MesReportInboundLedger.Entry entry(ResultSet row) throws SQLException {
		String id = row.getString("id");
		String request = row.getString("request_id");
		String fingerprint = row.getString("request_fingerprint");
		if (!row.getBoolean("matches_report") || request == null || request.isBlank() || fingerprint == null
				|| !fingerprint.matches("[0-9a-fA-F]{64}")) {
			return new MesReportInboundLedger.Entry(id, null, null, null, null, null, "原报工或入库申请归属待核");
		}
		BigDecimal allocated = row.getBigDecimal("allocated_quantity");
		BigDecimal released = row.getBigDecimal("released");
		if (allocated == null || allocated.signum() <= 0 || row.getLong("invalid") != 0
				|| released.signum() < 0 || released.compareTo(allocated) > 0) {
			return new MesReportInboundLedger.Entry(id, request, fingerprint, decimal(allocated), null, null, "原分配与红冲明细待核");
		}
		return new MesReportInboundLedger.Entry(id, request, fingerprint, decimal(allocated), decimal(released),
				decimal(allocated.subtract(released)), null);
	}

	/** 使用既有报工枚举识别历史别名；自定义或缺失的模式仍可查看原分配与箱单。 */
	private String canonicalMode(String code) {
		if (code == null || code.isBlank()) {
			return null;
		}
		try {
			return ReportModeEnum.fromCode(code).name();
		} catch (IllegalArgumentException unknownMode) {
			return null;
		}
	}

	private String decimal(BigDecimal value) {
		return value == null ? null : value.stripTrailingZeros().toPlainString();
	}

	private record Origin(long id, String task, String procedure, String arrange, String request, String unit, String reportMode) {}
}
