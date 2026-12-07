package com.kitex.mom.mes.mapper;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;

/** 原件纠正的数据库动作、永久回执和原业务数量核减。 */
@Repository
@RequiredArgsConstructor
public class MesOutsourceNgReverseStore {

	private final JdbcTemplate db;

	/** 核本版纠正保护已完整安装。未升级的库可继续使用原不良采集。 */
	public boolean ready() {
		return Boolean.TRUE.equals(db.queryForObject("""
				SELECT to_regprocedure('mom_mes.outsource_ng_reverse_ready_527()') IS NOT NULL
				   AND to_regprocedure('mom_mes.outsource_ng_plan_ready_527()') IS NOT NULL
				""", Boolean.class)) && Boolean.TRUE.equals(db.queryForObject("""
				SELECT mom_mes.outsource_ng_reverse_ready_527() AND mom_mes.outsource_ng_plan_ready_527()
				""", Boolean.class));
	}

	/** 核同租户、工厂下原隔离资格、当前审批和完整原号历史。 */
	public String desk(long tenant, String factory, long captureId) {
		return db.queryForObject("""
				SELECT mom_mes.outsource_ng_reverse_record_527(?, ?, ?)::text
				""", String.class, tenant, factory, captureId);
	}

	/** 只用当前组织及原隔离查找已受理的同请求号。 */
	public String receipt(long tenant, String factory, long captureId, String requestId) {
		return db.queryForObject("""
				SELECT mom_mes.outsource_ng_reverse_receipt_527(?, ?, ?, ?)::text
				""", String.class, tenant, factory, captureId, requestId);
	}

	/** 供质量原案只读预览识别同一案件已经实际整件恢复。 */
	public boolean posted(long tenant, String factory, long caseId) {
		return Boolean.TRUE.equals(db.queryForObject("""
				SELECT to_regprocedure('mom_mes.outsource_ng_reverse_posted_527(bigint,text,bigint)') IS NOT NULL
				""", Boolean.class)) && Boolean.TRUE.equals(db.queryForObject("""
				SELECT mom_mes.outsource_ng_reverse_posted_527(?, ?, ?)
				""", Boolean.class, tenant, factory, caseId));
	}

	/** 执行同号锁保护的动作。首次批准完成实物写入后仍须同事务核减报工和计划量。 */
	public String command(long tenant, String factory, long actor, String account, String requestId, String body) {
		return db.queryForObject("""
				SELECT mom_mes.outsource_ng_reverse_command_527(?, ?, ?, ?, ?, CAST(? AS jsonb))::text
				""", String.class, tenant, factory, actor, account, requestId, body);
	}

	/** 独立核对精确工单与 SQL 锁内的原不良累计，只减本次恢复的一件。 */
	public int subtractTask(long tenant, String factory, long taskId, BigDecimal before) {
		return db.update("""
				UPDATE mom_mes.mes_task
				SET un_pass_num = un_pass_num - 1
				WHERE tenant_id = ? AND factory_code = ? AND id = ? AND del_flag = '0'
				  AND un_pass_num = ? AND un_pass_num >= 1
				""", tenant, factory, taskId, before);
	}

	/** 独立核对实际派工归属同一工单后核减一件，和工单数量同事务提交。 */
	public int subtractArrange(long tenant, String factory, long arrangeId, String taskCode, BigDecimal before) {
		return db.update("""
				UPDATE mom_mes.mes_task_arrange
				SET un_pass_num = un_pass_num - 1
				WHERE tenant_id = ? AND factory_code = ? AND id = ? AND task_code = ? AND del_flag = '0'
				  AND un_pass_num = ? AND un_pass_num >= 1
				""", tenant, factory, arrangeId, taskCode, before);
	}

	/** 返回本笔纠正的当前计划投递状态。无计划来源的工单没有待发记录。 */
	public String planStatus(long tenant, String factory, String taskCode, String requestId) {
		return db.queryForObject("""
				SELECT (SELECT status FROM mom_mes.mes_source_quantity_plan_outbox
				        WHERE tenant_id = ? AND factory_code = ? AND task_code = ? AND request_id = ?)
				""", String.class, tenant, factory, taskCode, requestId);
	}

}
