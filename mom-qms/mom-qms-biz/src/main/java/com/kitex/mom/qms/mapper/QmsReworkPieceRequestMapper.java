package com.kitex.mom.qms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import com.kitex.mom.qms.dto.QmsReworkPieceApplicationDTO.Receipt;

/** 逐件返工申请原单。按当前组织、检验任务和实物读取，每次申请永久保留原依据。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface QmsReworkPieceRequestMapper {

	/** 检查申请原单和原任务的数据库保护，缺少章节时返回业务提示。 */
	@Select("SELECT to_regprocedure('mom_qms.rework_piece_request_ready_452()') IS NOT NULL")
	boolean installed();

	/** 申请单、质检任务和正式判定事件均应保有对应保护。 */
	@Select("SELECT mom_qms.rework_piece_request_ready_452()")
	boolean ready();

	String RECEIPT_COLUMNS = """
			SELECT id::text, request_id, tenant_id::text, factory_code, task_id::text, piece_id::text,
			       fingerprint, canonical, report_id::text, issue_no, stock_id::text, warehouse_code, site_code,
			       reason, status, actor_id::text, created_at, withdrawn_by::text, withdrawn_at
			FROM mom_qms.qms_rework_piece_request
			""";

	/** 指定请求号回读历史版本，省略时优先返回待交接单，否则返回最近一次申请。 */
	@Select(RECEIPT_COLUMNS + """
			WHERE tenant_id=#{tenant} AND factory_code=#{factory} AND task_id=#{task} AND piece_id=#{piece}
			  AND (CAST(#{request} AS text) IS NULL OR request_id=#{request})
			ORDER BY (status='REQUESTED') DESC, id DESC LIMIT 1
			""")
	Receipt find(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long task,
			@Param("piece") long piece, @Param("request") String request);

	/** PDA 从所选任务与已核准的原报工、规范码查找最近申请，撤回后仍可查询历史。 */
	@Select(RECEIPT_COLUMNS + """
			WHERE tenant_id=#{tenant} AND factory_code=#{factory} AND task_id=#{task}
			  AND report_id=#{report} AND canonical=#{canonical}
			ORDER BY (status='REQUESTED') DESC, id DESC LIMIT 1
			""")
	Receipt byReport(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long task,
			@Param("report") long report, @Param("canonical") String canonical);

	/** 原任务锁内创建，多个任务认领同一报工或库存由唯一索引互斥。 */
	@Insert("""
			INSERT INTO mom_qms.qms_rework_piece_request
			    (request_id, tenant_id, factory_code, task_id, piece_id, fingerprint, canonical,
			     report_id, issue_no, stock_id, warehouse_code, site_code, reason, actor_id)
			VALUES (#{request}, #{tenant}, #{factory}, #{task}, #{piece}, #{fingerprint}, #{canonical},
			        #{report}, #{plan}, #{stock}, #{warehouse}, #{site}, #{reason}, #{actor})
			""")
	int insert(@Param("request") String request, @Param("tenant") long tenant, @Param("factory") String factory,
			@Param("task") long task, @Param("piece") long piece, @Param("fingerprint") String fingerprint,
			@Param("canonical") String canonical, @Param("report") long report, @Param("plan") String plan,
			@Param("stock") long stock, @Param("warehouse") String warehouse, @Param("site") String site,
			@Param("reason") String reason, @Param("actor") long actor);

	/** 仅撤回这份仍待交接的申请，保留原申请人与时间。 */
	@Update("""
			UPDATE mom_qms.qms_rework_piece_request
			SET status='WITHDRAWN', withdrawn_by=#{actor}, withdrawn_at=clock_timestamp()
			WHERE tenant_id=#{tenant} AND factory_code=#{factory} AND task_id=#{task}
			  AND piece_id=#{piece} AND request_id=#{request} AND status='REQUESTED'
			""")
	int withdraw(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long task,
			@Param("piece") long piece, @Param("request") String request, @Param("actor") long actor);
}
