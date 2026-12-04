package com.kitex.mom.qms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.mom.qms.dto.QmsReportHandover.Command;
import com.kitex.mom.qms.dto.QmsReportHandover.Entry;
import com.kitex.mom.qms.dto.QmsReportHandover.ReturnReceipt;
import org.apache.ibatis.annotations.*;

import java.math.BigDecimal;
import java.util.List;

/** 按检验任务与原报工核对实送数量。所有读写条件均绑定实际租户和工厂。 */
@Mapper
@InterceptorIgnore(tenantLine = "true")
public interface QmsReportHandoverMapper {

	/**
	 * @param tenant 实际租户
	 * @param factory 实际工厂
	 * @param task 原质检任务
	 * @param report 原报工
	 */
	record Scope(long tenant, String factory, long task, long report) {
	}

	/**
	 * @param version 本报工最新流水序号
	 * @param received 本报工实收净量
	 * @param batchReceived 整批实收净量
	 * @param unit 本报工首次交接后冻结的单位
	 */
	record Totals(int version, int received, int batchReceived, String unit) {
	}

	String TASK = "tenant_id=#{s.tenant} AND factory_code=#{s.factory} AND task_id=#{s.task}";
	String REPORT = TASK + " AND report_id=#{s.report}";
	String COLUMNS = """
			h.request_id, h.version, h.original_version, h.quantity, h.unit,
			CASE WHEN h.original_version IS NULL THEN h.quantity - COALESCE((
				SELECT sum(r.quantity) FROM mom_qms.qms_report_handover r
				WHERE (r.tenant_id,r.factory_code,r.task_id,r.report_id,r.original_version)
				    = (h.tenant_id,h.factory_code,h.task_id,h.report_id,h.version)),0)::int END AS remaining,
			h.actor_id::text AS actor_id, h.occurred_at::text AS occurred_at, h.reason
			""";

	/** 查询兼容旧部署的安装状态；原作废流程仅在已安装时核实交接占用。 */
	@Select("SELECT to_regclass('mom_qms.qms_report_handover') IS NOT NULL")
	boolean installed();

	/** 旧版本仍可办理实物交接，车间签收需单独安装第441节。 */
	@Select("SELECT to_regclass('mom_qms.qms_report_return_receipt') IS NOT NULL")
	boolean returnReceiptsInstalled();

	/** 按本页流水范围回读签收人和原件，流水序号在当前报工及任务内唯一。 */
	@Select("""
			SELECT r.withdrawal_version, h.request_id AS withdrawal_request_id,
			       r.receiver_id::text AS receiver_id, r.received_at::text AS received_at
			FROM mom_qms.qms_report_return_receipt r
			JOIN mom_qms.qms_report_handover h
			  ON (h.tenant_id,h.factory_code,h.task_id,h.report_id,h.version)
			   = (r.tenant_id,r.factory_code,r.task_id,r.report_id,r.withdrawal_version)
			WHERE (r.tenant_id,r.factory_code,r.task_id,r.report_id) = (#{s.tenant},#{s.factory},#{s.task},#{s.report})
			  AND r.withdrawal_version BETWEEN #{first} AND #{last}
			ORDER BY r.withdrawal_version DESC
			""")
	List<ReturnReceipt> returnReceipts(@Param("s") Scope scope, @Param("first") int first, @Param("last") int last);

	/** 调用方持有原任务行锁，数据库同时核实退件身份、不同办理人及唯一性。 */
	@Insert("""
			INSERT INTO mom_qms.qms_report_return_receipt
			    (tenant_id,factory_code,task_id,report_id,withdrawal_version,receiver_id)
			VALUES (#{s.tenant},#{s.factory},#{s.task},#{s.report},#{version},#{actor})
			""")
	int signReturn(@Param("s") Scope scope, @Param("version") int version, @Param("actor") long actor);

	@Select("SELECT coalesce(max(version) FILTER (WHERE report_id=#{s.report}),0) AS version, "
			+ "coalesce(sum(CASE WHEN original_version IS NULL THEN quantity ELSE -quantity END) FILTER (WHERE report_id=#{s.report}),0)::int AS received, "
			+ "coalesce(sum(CASE WHEN original_version IS NULL THEN quantity ELSE -quantity END),0)::int AS batch_received, max(unit) FILTER (WHERE report_id=#{s.report}) AS unit "
			+ "FROM mom_qms.qms_report_handover WHERE " + TASK)
	Totals totals(@Param("s") Scope scope);

	@Select("SELECT " + COLUMNS + " FROM mom_qms.qms_report_handover h WHERE " + REPORT
			+ " AND arrange_id=#{arrange} AND record_id=#{record} AND version=#{version}")
	Entry entry(@Param("s") Scope scope, @Param("arrange") long arrange, @Param("record") long record,
			@Param("version") int version);

	@Select("SELECT " + COLUMNS + " FROM mom_qms.qms_report_handover h WHERE " + REPORT
			+ " AND arrange_id=#{arrange} AND record_id=#{record} AND (#{before}=0 OR version < #{before}) ORDER BY version DESC LIMIT 21")
	List<Entry> entries(@Param("s") Scope scope, @Param("arrange") long arrange, @Param("record") long record,
			@Param("before") int before);

	/** 同一原任务下，本报工的入口派工及原报检必须与首次交接一致。 */
	@Select("SELECT count(*) FROM mom_qms.qms_report_handover WHERE " + REPORT
			+ " AND (arrange_id<>#{arrange} OR record_id<>#{record} OR source_request_id<>#{request})")
	int mismatches(@Param("s") Scope scope, @Param("arrange") long arrange, @Param("record") long record,
			@Param("request") String request);

	@Insert("""
			INSERT INTO mom_qms.qms_report_handover
			    (tenant_id,factory_code,task_id,report_id,arrange_id,record_id,request_id,version,original_version,
			     source_request_id,stage,unit,quantity,actor_id,reason,report_effective,report_pending,mes_fingerprint,qms_fingerprint)
			VALUES (#{s.tenant},#{s.factory},#{s.task},#{s.report},#{arrange},#{record},#{cmd.requestId},#{cmd.expectedVersion}+1,
			        #{cmd.originalVersion},#{cmd.sourceRequestId},#{stage},#{cmd.unit},#{cmd.quantity},#{actor},#{reason},
			        #{effective},#{pending},#{mesHash},#{qmsHash})
			""")
	int insert(@Param("s") Scope scope, @Param("arrange") long arrange, @Param("record") long record,
			@Param("cmd") Command command, @Param("stage") String stage, @Param("actor") long actor,
			@Param("reason") String reason, @Param("effective") BigDecimal effective,
			@Param("pending") BigDecimal pending, @Param("mesHash") String mesHash, @Param("qmsHash") String qmsHash);
}
