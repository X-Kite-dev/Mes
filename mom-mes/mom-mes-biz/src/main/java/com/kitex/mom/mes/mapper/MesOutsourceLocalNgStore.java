package com.kitex.mom.mes.mapper;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.dto.MesProductionNgCaptureDTO;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskReportUnqualifiedEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 原生不良隔离与同件委外接续签收之间的实物过账及永久查证。 */
@Repository
@RequiredArgsConstructor
public class MesOutsourceLocalNgStore {

	private final JdbcTemplate db;

	/** 旧库可以继续处理普通不良。安装了新入口时须核实完整数据库守卫。 */
	public boolean installed() {
		boolean present = Boolean.TRUE.equals(db.queryForObject("""
				SELECT to_regprocedure('mom_mes.outsource_local_ng_ready_525()') IS NOT NULL
				""", Boolean.class));
		if (present && !Boolean.TRUE.equals(db.queryForObject("""
				SELECT mom_mes.outsource_local_ng_ready_525()
				""", Boolean.class))) {
			throw new CheckedException("委外后继不良隔离保护未就绪，请核对累计升级 V4 第 525 节");
		}
		return present;
	}

	/**
	 * 从已确认的本派工接收库存出流。仅供原报告与真实隔离库存同事务内调用。
	 *
	 * @param arrange 实际派工
	 * @param report 已持久化的本次原生不良报告
	 * @param stockId 已核对为预览指定签收的唯一实物库存
	 * @param eventId 本次实际原件移动的永久主键
	 * @param actorId 实际办理人主键
	 * @param actorCode 实际办理账号
	 * @return 已扣减真实原件并记录凭证
	 */
	public boolean consume(MesTaskArrangeEntity arrange, MesTaskReportUnqualifiedEntity report,
			long stockId, long eventId, long actorId, String actorCode) {
		return Boolean.TRUE.equals(db.queryForObject("""
				SELECT mom_mes.post_outsource_local_ng_525(?, ?, ?, ?, ?, ?, ?, ?)
				""", Boolean.class, arrange.getTenantId(), arrange.getFactoryCode(), arrange.getId(),
				report.getId(), stockId, eventId, actorId, actorCode));
	}

	/**
	 * 永久来源为原报告当时实扣的库存和原签收，历史查询无需在制库存仍可用。
	 *
	 * @param report 已核对的原报告
	 * @return 接续证据，沿普通/直接委外路径的原报告为空
	 */
	public MesProductionNgCaptureDTO.LocalReceipt source(MesTaskReportUnqualifiedEntity report) {
		if (!installed()) {
			return null;
		}
		return db.query("""
				SELECT receipt_id::text, transfer_id::text, stock_id::text, canonical
				FROM mom_mes.outsource_local_ng_source_525(?, ?, ?)
				""", (row, index) -> new MesProductionNgCaptureDTO.LocalReceipt(
						row.getString(1), row.getString(2), row.getString(3), row.getString(4)),
				report.getTenantId(), report.getFactoryCode(), report.getId()).stream().findFirst().orElse(null);
	}
}
