package com.kitex.mom.mes.mapper;

import com.kitex.mom.mes.entity.MesApsBatchAllocationEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** 委外末序实物事件、冻结来源计划份额及后台确认进度的本地持久化。 */
@Repository
@RequiredArgsConstructor
public class MesOutsourceTerminalPlanStore {

	private static final String ELIGIBLE = """
			status <> 'RECEIVED' AND next_attempt_at <= localtimestamp
			AND NOT EXISTS (
			    SELECT 1 FROM mom_mes.mes_outsource_terminal_plan_524 prior
			    WHERE (prior.tenant_id, prior.factory_code, prior.task_id)
			        = (p.tenant_id, p.factory_code, p.task_id)
			      AND prior.sequence_no < p.sequence_no AND prior.status <> 'RECEIVED'
			)
			""";

	private final JdbcTemplate db;

	/** 新章未安装时后台无可运行候选。真实查询错误仍按原异常上报。 */
	public List<Candidate> due() {
		if (!Boolean.TRUE.equals(db.queryForObject("""
				SELECT pg_catalog.to_regclass('mom_mes.mes_outsource_terminal_plan_524') IS NOT NULL
				""", Boolean.class))) {
			return List.of();
		}
		return db.query("""
				SELECT p.event_id, p.tenant_id, p.factory_code
				FROM mom_mes.mes_outsource_terminal_plan_524 p WHERE
				""" + ELIGIBLE + """
				ORDER BY p.next_attempt_at, p.event_id LIMIT 100
				""", (rs, index) -> new Candidate(rs.getLong(1), rs.getLong(2), rs.getString(3)));
	}

	/**
	 * 进入实际组织后领取任务最早的未确认事件。锁内再次核顺序，另一实例已领取直接返回空。
	 *
	 * @param candidate 实际组织与原事件身份
	 * @return 可办理原件，未到期、被占用或已确认时为空
	 */
	public Posting lock(Candidate candidate) {
		return db.query("""
				SELECT p.task_id, p.handover_id, p.ledger_flow_id, p.original_event_id,
				       p.quantity, p.unit, p.shares::text AS shares
				FROM mom_mes.mes_outsource_terminal_plan_524 p
				WHERE (p.tenant_id, p.factory_code, p.event_id) = (?, ?, ?) AND
				""" + ELIGIBLE + """
				FOR UPDATE OF p SKIP LOCKED
				""", (rs, index) -> new Posting(candidate, rs.getLong("task_id"), rs.getLong("handover_id"),
						rs.getLong("ledger_flow_id"), rs.getObject("original_event_id", Long.class),
						rs.getBigDecimal("quantity"), rs.getString("unit"), rs.getString("shares")),
				candidate.tenantId(), candidate.factoryCode(), candidate.eventId()).stream().findFirst().orElse(null);
	}

	/**
	 * 读取本次完整红冲所对应且已获 PLAN 确认的实收份额。
	 *
	 * @param posting 已领取的红冲原件
	 * @return 不可变正向来源正文
	 */
	public String originalShares(Posting posting) {
		var candidate = posting.candidate();
		return db.queryForObject("""
				SELECT shares::text FROM mom_mes.mes_outsource_terminal_plan_524
				WHERE (tenant_id, factory_code, task_id, handover_id, event_id) = (?, ?, ?, ?, ?)
				  AND action = 'RECEIVE' AND status = 'RECEIVED' AND quantity = ? AND unit = ?
				""", String.class, candidate.tenantId(), candidate.factoryCode(), posting.taskId(),
				posting.handoverId(), posting.originalEventId(), posting.quantity(), posting.unit());
	}

	/** 按物理原工单查同组织 APS 锁身份。锁定后必须再读取原工单。 */
	public MesTaskEntity task(Posting posting, boolean lock) {
		var candidate = posting.candidate();
		return db.query("""
				SELECT id, tenant_id, factory_code, code, mat_code, plan_no, aps_task_id,
				       aps_batch_id, aps_batch_no, aps_batch_fingerprint, resource_type,
				       notice_num, in_stock_num, inbound_allocation_mode
				FROM mom_mes.mes_task
				WHERE (tenant_id, factory_code, id, del_flag) = (?, ?, ?, '0')
				""" + (lock ? " FOR UPDATE" : ""), (rs, index) -> {
					var task = new MesTaskEntity();
					task.setId(rs.getLong("id"));
					task.setTenantId(rs.getLong("tenant_id"));
					task.setFactoryCode(rs.getString("factory_code"));
					task.setCode(rs.getString("code"));
					task.setMatCode(rs.getString("mat_code"));
					task.setPlanNo(rs.getString("plan_no"));
					task.setApsTaskId(rs.getObject("aps_task_id", Long.class));
					task.setApsBatchId(rs.getObject("aps_batch_id", Long.class));
					task.setApsBatchNo(rs.getString("aps_batch_no"));
					task.setApsBatchFingerprint(rs.getString("aps_batch_fingerprint"));
					task.setResourceType(rs.getString("resource_type"));
					task.setNoticeNum(rs.getBigDecimal("notice_num"));
					task.setInStockNum(rs.getBigDecimal("in_stock_num"));
					task.setInboundAllocationMode(rs.getString("inbound_allocation_mode"));
					return task;
				}, candidate.tenantId(), candidate.factoryCode(), posting.taskId()).stream().findFirst().orElse(null);
	}

	/** 从同厂同工单按原下达顺序锁完整 APS 分配集，历史额度和当前余额均使用原精度。 */
	public List<MesApsBatchAllocationEntity> allocations(MesTaskEntity task) {
		return db.query("""
				SELECT id, tenant_id, factory_code, mes_task_id, mes_task_code, aps_task_id, aps_batch_id,
				       aps_batch_no, aps_batch_fingerprint, allocation_seq, issue_id, issue_no,
				       allocated_quantity, in_stock_quantity, del_flag
				FROM mom_mes.mes_aps_batch_allocation
				WHERE (tenant_id, factory_code, mes_task_id) = (?, ?, ?)
				ORDER BY allocation_seq, id FOR UPDATE
				""", (rs, index) -> {
					var row = new MesApsBatchAllocationEntity()
							.setFactoryCode(rs.getString("factory_code"))
							.setMesTaskId(rs.getLong("mes_task_id"))
							.setMesTaskCode(rs.getString("mes_task_code"))
							.setApsTaskId(rs.getObject("aps_task_id", Long.class))
							.setApsBatchId(rs.getObject("aps_batch_id", Long.class))
							.setApsBatchNo(rs.getString("aps_batch_no"))
							.setApsBatchFingerprint(rs.getString("aps_batch_fingerprint"))
							.setAllocationSeq(rs.getObject("allocation_seq", Integer.class))
							.setIssueId(rs.getObject("issue_id", Long.class))
							.setIssueNo(rs.getString("issue_no"))
							.setAllocatedQuantity(rs.getBigDecimal("allocated_quantity"))
							.setInStockQuantity(rs.getBigDecimal("in_stock_quantity"));
					row.setId(rs.getLong("id"));
					row.setTenantId(rs.getLong("tenant_id"));
					row.setDelFlag(rs.getString("del_flag"));
					return row;
				}, task.getTenantId(), task.getFactoryCode(), task.getId());
	}

	/** 只更新原分配行的实收净量，不变更计划下达量及生产实绩。 */
	public int saveAllocation(MesApsBatchAllocationEntity row, BigDecimal quantity) {
		return db.update("""
				UPDATE mom_mes.mes_aps_batch_allocation SET in_stock_quantity = ?
				WHERE (tenant_id, factory_code, mes_task_id, id, del_flag) = (?, ?, ?, ?, '0')
				  AND in_stock_quantity IS NOT DISTINCT FROM ?
				""", quantity, row.getTenantId(), row.getFactoryCode(), row.getMesTaskId(), row.getId(),
				row.getInStockQuantity());
	}

	/** 委外实物不经过普通本地报工待入库台账，只登记原工单实收净量。 */
	public int saveTaskNet(MesTaskEntity task, BigDecimal quantity) {
		return db.update("""
				UPDATE mom_mes.mes_task SET in_stock_num = ?
				WHERE (tenant_id, factory_code, id, del_flag) = (?, ?, ?, '0')
				  AND in_stock_num IS NOT DISTINCT FROM ?
				""", quantity, task.getTenantId(), task.getFactoryCode(), task.getId(), task.getInStockNum());
	}

	/** 同一个 MES 本地事务内冻结来源份额及完成本地净量登记。 */
	public int ready(Candidate row, String shares) {
		return db.update("""
				UPDATE mom_mes.mes_outsource_terminal_plan_524
				SET shares = ?::jsonb, status = 'READY', last_error = NULL
				WHERE (tenant_id, factory_code, event_id) = (?, ?, ?) AND shares IS NULL
				""", shares, row.tenantId(), row.factoryCode(), row.eventId());
	}

	/** 收到 PLAN 的正式成功回执后关闭原待发，后继物理事件此时才允许发送。 */
	public int confirm(Candidate row) {
		return db.update("""
				UPDATE mom_mes.mes_outsource_terminal_plan_524
				SET status = 'RECEIVED', attempt_count = attempt_count + 1,
				    next_attempt_at = NULL, confirmed_at = localtimestamp, last_error = NULL
				WHERE (tenant_id, factory_code, event_id) = (?, ?, ?) AND shares IS NOT NULL AND status <> 'RECEIVED'
				""", row.tenantId(), row.factoryCode(), row.eventId());
	}

	/** 独立记录本次失败。若其他实例已接手或完成，保持该实例的进度。 */
	public int defer(Candidate row, String error) {
		return db.update("""
				UPDATE mom_mes.mes_outsource_terminal_plan_524
				SET status = 'RETRY_WAIT', attempt_count = attempt_count + 1, last_error = ?,
				    next_attempt_at = localtimestamp
				        + make_interval(secs => least(3600, 30 * (1 << least(7, attempt_count)::integer)))
				WHERE (tenant_id, factory_code, event_id) = (?, ?, ?) AND status <> 'RECEIVED'
				  AND next_attempt_at <= localtimestamp
				""", error, row.tenantId(), row.factoryCode(), row.eventId());
	}

	/** 归属明确的后台待处理事件，身份源自已提交的实物流转。 */
	public record Candidate(long eventId, long tenantId, String factoryCode) {
	}

	/**
	 * @param candidate 已在实际组织领取的原事件
	 * @param taskId 原 APS 工单
	 * @param handoverId 本轮整份实物交仓主键
	 * @param ledgerFlowId 本次实际 WMS 入库或批准红冲流水
	 * @param originalEventId 仅红冲有值，指向同轮原实收正向事件
	 * @param quantity 本次实物单位下的正数量
	 * @param unit 原实际库存单位
	 * @param shares 正负原计划分录正文，尚未完成本地归集时为空
	 */
	public record Posting(Candidate candidate, long taskId, long handoverId, long ledgerFlowId,
			Long originalEventId, BigDecimal quantity, String unit, String shares) {
	}
}
