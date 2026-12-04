package com.kitex.mom.qms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.mom.qms.dto.QmsDispositionReturnDTO.Apply;
import com.kitex.mom.qms.dto.QmsDispositionReturnDTO.Case;
import com.kitex.mom.qms.entity.QmsProcedureDispositionReceiptEntity;
import org.apache.ibatis.annotations.*;

import java.util.List;

/** 退回原件以真实租户、工厂及任务读取；申请和复核在同一原质检任务锁内办理。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface QmsDispositionReturnMapper {
	String SCOPE = "tenant_id=#{tenant} AND factory_code=#{factory} AND task_id=#{task}";
	String COLUMNS = """
			CAST(id AS varchar) AS id, CAST(receipt_id AS varchar) AS receipt_id, request_key,
			CAST(head_event_id AS varchar) AS head_id, head_fingerprint AS fingerprint, return_quantity AS quantity,
			reason, CAST(requested_by AS varchar) AS requested_by, requested_at, status,
			CAST(reviewed_by AS varchar) AS reviewed_by, review_note, reviewed_at, withdrawn_at,
			(SELECT CAST(r.event_id AS varchar) FROM mom_qms.qms_procedure_disposition_receipt r
			 WHERE r.id=qms_disposition_return.receipt_id AND r.task_id=qms_disposition_return.task_id
			   AND r.tenant_id=qms_disposition_return.tenant_id AND r.factory_code=qms_disposition_return.factory_code)
			   AS disposition_event_id,
			(SELECT p.phase FROM mom_qms.qms_disposition_return_preparation p WHERE p.id=qms_disposition_return.id
			   AND p.tenant_id=qms_disposition_return.tenant_id AND p.factory_code=qms_disposition_return.factory_code
			   AND p.task_id=qms_disposition_return.task_id) AS preparation_phase,
			CAST(q.fact->>'receiptRemaining' AS integer) AS quality_receipt_remaining,
			CAST(q.fact->'source'->>'usableNum' AS integer) AS quality_usable_after,
			CAST(q.fact->'source'->>'num' AS integer)-CAST(q.fact->'source'->>'handleNum' AS integer) AS quality_pending_after,
			CAST(mes_released_by AS varchar) AS mes_released_by, CAST(completed_by AS varchar) AS completed_by, completed_at
			""";

	/** 按申请主键关联已提交的正式减量原件，历史版本或尚未入账的申请返回空余额。 */
	String CASES = """
			 FROM mom_qms.qms_disposition_return
			 LEFT JOIN LATERAL (
			     SELECT CAST(e.payload AS jsonb) AS fact FROM mom_qms.qms_inspection_event e
			     WHERE e.id=qms_disposition_return.id AND e.tenant_id=qms_disposition_return.tenant_id
			       AND e.factory_code=qms_disposition_return.factory_code AND e.task_id=qms_disposition_return.task_id
			       AND e.inspection_type='PROCEDURE' AND e.event_type='DISP_RETURN'
			 ) q ON true WHERE
			""";

	/** 按原批准申请确认 QMS 减量，回读首次登记的事件号。 */
	@Select(value = """
			SELECT CAST(mom_qms.post_quality_return_435(#{tenant},#{factory},#{task},#{id},#{actor},#{account}) AS jsonb)->>'eventId'
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String postQuality(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("task") Long task,
			@Param("id") Long id, @Param("actor") Long actor, @Param("account") String account);

	/** 按稳定主键向前翻页，不把任务累计量反推成某次处置。 */
	@Select("SELECT * FROM mom_qms.qms_procedure_disposition_receipt WHERE " + SCOPE
			+ " AND (#{before} = 0 OR id < #{before}) ORDER BY id DESC LIMIT 21")
	List<QmsProcedureDispositionReceiptEntity> sources(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("task") Long task, @Param("before") long before);

	@Select("SELECT * FROM mom_qms.qms_procedure_disposition_receipt WHERE " + SCOPE + " AND id=#{id}")
	QmsProcedureDispositionReceiptEntity source(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("task") Long task, @Param("id") Long id);

	@Select("SELECT " + COLUMNS + CASES + SCOPE
			+ " AND (#{before} = 0 OR id < #{before}) ORDER BY id DESC LIMIT 21")
	List<Case> cases(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("task") Long task,
			@Param("before") long before);

	@Select("SELECT " + COLUMNS + CASES + SCOPE + " AND request_key=#{key}")
	Case original(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("task") Long task,
			@Param("key") String key);

	@Select("SELECT " + COLUMNS + CASES + SCOPE + " AND id=#{id}")
	Case byId(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("task") Long task,
			@Param("id") Long id);

	@Select("SELECT count(*) FROM mom_qms.qms_disposition_return WHERE " + SCOPE
			+ " AND status IN ('PENDING_REVIEW','APPROVED')")
	int active(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("task") Long task);

	@Insert("""
			INSERT INTO mom_qms.qms_disposition_return
				(id,tenant_id,factory_code,task_id,request_key,receipt_id,head_event_id,head_fingerprint,
				return_quantity,reason,requested_by)
			VALUES (#{id},#{tenant},#{factory},#{task},#{cmd.requestKey},#{receipt},#{head},#{cmd.fingerprint},
				#{cmd.quantity},#{reason},#{actor})
			""")
	int insert(@Param("id") Long id, @Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("task") Long task, @Param("cmd") Apply command, @Param("receipt") Long receipt,
			@Param("head") Long head, @Param("reason") String reason, @Param("actor") Long actor);

	@Update("UPDATE mom_qms.qms_disposition_return SET status=#{status},reviewed_by=#{actor},"
			+ "review_note=#{note},reviewed_at=current_timestamp WHERE " + SCOPE
			+ " AND id=#{id} AND status='PENDING_REVIEW' AND requested_by<>#{actor}")
	int review(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("task") Long task,
			@Param("id") Long id, @Param("status") String status, @Param("actor") Long actor, @Param("note") String note);

	@Update("UPDATE mom_qms.qms_disposition_return SET status='WITHDRAWN',withdrawn_at=current_timestamp WHERE "
			+ SCOPE + " AND id=#{id} AND requested_by=#{actor} AND status IN ('PENDING_REVIEW','APPROVED')")
	int withdraw(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("task") Long task,
			@Param("id") Long id, @Param("actor") Long actor);
}
