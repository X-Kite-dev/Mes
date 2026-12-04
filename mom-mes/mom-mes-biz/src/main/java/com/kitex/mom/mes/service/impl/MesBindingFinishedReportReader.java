package com.kitex.mom.mes.service.impl;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.dto.MesBindingFinishedReports;
import com.kitex.mom.mes.dto.MesReportInboundLedger;
import com.kitex.mom.mes.entity.MesIdentifierBindingEntity;
import com.kitex.mom.mes.service.MesIdentifierBindingService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** 从历史占用回看该件产品的末序报工及入库申请。外码释放或重用均不改变原件的内部 SN。 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class MesBindingFinishedReportReader {

	private static final int PAGE_SIZE = 20;
	private static final String FINISHED_REPORTS = """
			FROM mom_mes.mes_task_report r
			WHERE r.tenant_id=:tenant AND r.factory_code=:factory AND r.task_code=:task
			  AND r.transfer_code=:identifier AND r.del_flag='0'
			  AND r.report_mode IN ('ONE_CODE','PACKAGE_ONE_CODE')
			  AND EXISTS (
			      SELECT 1 FROM mom_mes.mes_task_arrange a
			      WHERE a.tenant_id=r.tenant_id AND a.factory_code=r.factory_code AND a.task_code=r.task_code
			        AND a.code=r.arrange_code AND a.del_flag='0'
			      GROUP BY a.code
			      HAVING count(*)=1 AND bool_and(a.last_route IS TRUE AND a.produce_task_code=r.produce_task_code))
			""";

	private final MesIdentifierBindingService bindings;
	private final NamedParameterJdbcTemplate db;
	private final MesReportInboundLedgerReader ledger;

	/** 每页二十笔，同一产品可以有旧冲销、重报等多笔记录，由岗位选择原报工。 */
	public MesBindingFinishedReports read(long bindingId, int page) {
		if (page < 1) {
			throw new CheckedException("末序报工页码须为正数");
		}
		var binding = bindings.evidence(bindingId);
		var origin = originParameters(binding);
		var rows = db.query("""
				SELECT r.id, r.arrange_code, r.produce_task_code, r.status, r.execution_kind
				""" + FINISHED_REPORTS + " ORDER BY r.id DESC LIMIT :limit OFFSET :offset",
				origin.addValue("limit", PAGE_SIZE + 1).addValue("offset", (page - 1L) * PAGE_SIZE),
				(row, index) -> new MesBindingFinishedReports.Report(row.getString("id"), row.getString("arrange_code"),
						row.getString("produce_task_code"), row.getString("status"), row.getString("execution_kind")));
		boolean more = rows.size() > PAGE_SIZE;
		return new MesBindingFinishedReports(Long.toString(bindingId), binding.getTenantId().toString(),
				binding.getFactoryCode(), binding.getTaskId().toString(), binding.getTaskCode(),
				binding.getCanonicalIdentifier(), page, more, more ? rows.subList(0, PAGE_SIZE) : rows);
	}

	/** 只读该实例原工单、原 SN 的所选末序报工分配，仓库单据另行核仓库权限。 */
	public MesReportInboundLedger inbound(long bindingId, long reportId, int page) {
		var binding = bindings.evidence(bindingId);
		var origin = originParameters(binding);
		var matches = db.queryForObject("SELECT count(*) " + FINISHED_REPORTS + " AND r.id=:report",
				origin.addValue("report", reportId), Integer.class);
		if (!Integer.valueOf(1).equals(matches)) {
			throw new CheckedException("所选报工未归属本实例的原工单、内部 SN 和末序派工");
		}
		return ledger.read(reportId, page);
	}

	/** 老工单号可能重复。核原工单主键与首次绑定报工后，才以工单号和内部 SN 查询后段。 */
	private MapSqlParameterSource originParameters(MesIdentifierBindingEntity binding) {
		var params = new MapSqlParameterSource("tenant", binding.getTenantId())
				.addValue("factory", binding.getFactoryCode()).addValue("taskId", binding.getTaskId())
				.addValue("task", binding.getTaskCode()).addValue("identifier", binding.getCanonicalIdentifier())
				.addValue("binding", binding.getId()).addValue("bindReport", binding.getBindReportId());
		var tasks = db.queryForList("""
				SELECT id FROM mom_mes.mes_task
				WHERE tenant_id=:tenant AND factory_code=:factory AND code=:task AND del_flag='0' LIMIT 2
				""", params, Long.class);
		if (tasks.size() != 1 || !tasks.get(0).equals(binding.getTaskId())) {
			throw new CheckedException("占用实例的原工单归属待核");
		}
		var count = db.queryForObject("""
				SELECT count(*) FROM mom_mes.mes_task_report
				WHERE tenant_id=:tenant AND factory_code=:factory AND task_code=:task AND del_flag='0'
				  AND id=:bindReport AND identifier_binding_id=:binding AND identifier_node_action='BIND'
				  AND transfer_code=:identifier
				""", params, Integer.class);
		if (!Integer.valueOf(1).equals(count)) {
			throw new CheckedException("原绑定报工与占用实例或内部 SN 不一致，请核对原件");
		}
		return params;
	}
}
