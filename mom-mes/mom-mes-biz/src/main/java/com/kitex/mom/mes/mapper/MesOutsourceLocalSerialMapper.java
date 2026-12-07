package com.kitex.mom.mes.mapper;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 读取真实在制签收，并调用委外单件后续报工的原件扣减及逆向事务。 */
@Repository
@RequiredArgsConstructor
public class MesOutsourceLocalSerialMapper {

	private final JdbcTemplate db;

	/** 已部署的查询结果区分普通单件和等待实际签收的委外单件。 */
	public boolean installed() {
		boolean installed = Boolean.TRUE.equals(db.queryForObject("""
				SELECT pg_catalog.to_regclass('mom_mes.mes_outsource_local_serial_use_523') IS NOT NULL
				""", Boolean.class));
		if (installed && !Boolean.TRUE.equals(db.queryForObject("""
				SELECT mom_mes.outsource_local_serial_ready_523()
				""", Boolean.class))) {
			throw new CheckedException("委外单件后续交接保护未就绪，请核对累计升级 V4 第 523 节");
		}
		return installed;
	}

	/** 当前组织内按实际派工和已解析的规范码查唯一可耗用库存。 */
	public Input input(MesTaskArrangeEntity arrange, String canonical) {
		return db.queryForObject("""
				SELECT required, stock_id, receipt_id, transfer_id
				FROM mom_mes.outsource_local_serial_input_523(?, ?, ?, ?)
				""", (row, index) -> new Input(row.getBoolean("required"), row.getObject("stock_id", Long.class),
						row.getObject("receipt_id", Long.class), row.getObject("transfer_id", Long.class)),
				arrange.getTenantId(), arrange.getFactoryCode(), arrange.getId(), canonical);
	}

	/** 消费原生报工保存后重核的同一签收库存，实际出库与报工同事务。 */
	public boolean consume(MesTaskArrangeEntity arrange, String kind, long reportId, long stockId,
			long eventId, long actorId, String actorCode) {
		return Boolean.TRUE.equals(db.queryForObject("""
				SELECT mom_mes.post_outsource_local_serial_523(?, ?, ?, ?, ?, ?, ?, ?, ?)
				""", Boolean.class, arrange.getTenantId(), arrange.getFactoryCode(), arrange.getId(), kind,
				reportId, stockId, eventId, actorId, actorCode));
	}

	/** 原报工当前尚未恢复的接续用料，用于保留整件审批和原路恢复。 */
	public boolean hasGoodUse(MesTaskReportEntity report) {
		return Boolean.TRUE.equals(db.queryForObject("""
				SELECT EXISTS (
				    SELECT 1 FROM mom_mes.mes_outsource_local_serial_use_523 c
				    WHERE (c.tenant_id,c.factory_code,c.report_id,c.report_kind,c.action)=(?, ?, ?, 'GOOD', 'CONSUME')
				      AND NOT EXISTS (
				          SELECT 1 FROM mom_mes.mes_outsource_local_serial_use_523 r
				          WHERE (r.tenant_id,r.factory_code,r.report_id,r.report_kind,r.action)
				              =(c.tenant_id,c.factory_code,c.report_id,'GOOD','RESTORE')
				      )
				)
				""", Boolean.class, report.getTenantId(), report.getFactoryCode(), report.getId()));
	}

	/** 沿原审批子请求，把原报工耗用恢复至相同签收库存。 */
	public boolean restore(MesTaskReportEntity report, long reviewId, String childRequest,
			long eventId, long reviewerId, String reviewerCode) {
		return Boolean.TRUE.equals(db.queryForObject("""
				SELECT mom_mes.restore_outsource_local_serial_523(?, ?, ?, ?, ?, ?, ?, ?)
				""", Boolean.class, report.getTenantId(), report.getFactoryCode(), report.getId(),
				reviewId, childRequest, eventId, reviewerId, reviewerCode));
	}

	/**
	 * @param required 该实物有已接受的委外接续祖先，须经实际在制签收
	 * @param stockId 本派工实际接收后可耗用的唯一原库存，尚未签收时为空
	 * @param receiptId 实际签收事件主键，尚未签收时为空
	 * @param transferId 同一实物的原在制转运单主键，尚未签收时为空
	 */
	public record Input(boolean required, Long stockId, Long receiptId, Long transferId) {
	}
}
