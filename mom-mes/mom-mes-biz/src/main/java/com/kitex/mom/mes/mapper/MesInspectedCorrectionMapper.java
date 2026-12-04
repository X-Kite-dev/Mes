package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.support.MesQualityEvidenceSupport.TaskReference;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.util.List;

import com.kitex.mom.mes.dto.MesReportReverseRequestDTO.ReturnAllocation;
import com.kitex.mom.mes.entity.MesReportReverseRequestEntity;

/** 原报工的跨阶段退件依据与本域已使用份额。QMS 的原任务锁与 MES 业务事务共用连接。 */
@Mapper
@InterceptorIgnore(tenantLine = "true")
public interface MesInspectedCorrectionMapper {
	String BASIS = "mom_qms.report_return_stage_442(bigint,text,bigint,bigint,bigint,bigint,text,text,text,text,text,text,bigint[],boolean)";

	/** 旧库或独立运行账号尚未取得取证函数权限时，原免检操作仍可独立办理。 */
	@Select("SELECT CASE WHEN coalesce(has_schema_privilege(current_user,to_regnamespace('mom_qms'),'USAGE'),false)"
			+ " THEN coalesce(has_function_privilege(to_regprocedure('" + BASIS + "'),'EXECUTE'),false)"
			+ " AND coalesce(has_table_privilege(to_regclass('mom_mes.mes_inspected_correction_share'),'SELECT'),false)"
			+ " AND coalesce(has_table_privilege(to_regclass('mom_mes.mes_inspected_correction_share'),'INSERT'),false)"
			+ " ELSE false END")
	boolean installed();

	/** QMS 核原任务、原报检与所有实物流水。写事务按任务主键顺序取得共享行锁。 */
	@Select("""
			SELECT mom_qms.report_return_stage_442(#{r.tenantId},#{r.factoryCode},#{i.inspectionId},#{r.id},
			    #{arrange},#{i.recordId},#{i.requestId},#{i.stage},#{r.taskCode},#{r.produceTaskCode},
			    #{r.matCode},#{r.reportUnit},string_to_array(#{ids},',')::bigint[],#{lock})::text
			""")
	String basis(@Param("r") MesTaskReportEntity report, @Param("arrange") long arrange,
			@Param("i") TaskReference stage, @Param("ids") String ids, @Param("lock") boolean lock);

	/** 以原撤回序号为键读已过账份额，单笔签收可以分次扣减。 */
	@Select("""
			SELECT coalesce(jsonb_object_agg(version, total),'{}')::text FROM (
			    SELECT withdrawal_version AS version, sum(quantity) AS total
			    FROM mom_mes.mes_inspected_correction_share
			    WHERE tenant_id=#{r.tenantId} AND factory_code=#{r.factoryCode} AND report_id=#{r.id} AND task_id=#{task}
			    GROUP BY withdrawal_version
			) used
			""")
	String spent(@Param("r") MesTaskReportEntity report, @Param("task") long task);

	/** 只认当前批准事务已经逐阶段分配的原单，普通冲销入口不可借用其他申请的份额。 */
	@Select("""
			WITH application AS (
			    SELECT id, (evidence_snapshot::jsonb->>'inspectedReturnBasis')::jsonb->'stages' AS stages
			    FROM mom_mes.mes_report_reverse_request
			    WHERE tenant_id=#{r.tenantId} AND factory_code=#{r.factoryCode} AND report_id=#{r.id}
			      AND id=#{request} AND status='SUBMITTED' AND correction_mode='PARTIAL_QUANTITY'
			      AND evidence_fingerprint=#{fingerprint} AND correction_quantity=#{amount}
			), expected AS (
			    SELECT (stage->>'task')::bigint AS task_id FROM application, jsonb_array_elements(stages) stage
			), used AS (
			    SELECT s.task_id, sum(s.quantity) AS quantity
			    FROM mom_mes.mes_inspected_correction_share s JOIN application a ON a.id=s.request_id
			    WHERE s.tenant_id=#{r.tenantId} AND s.factory_code=#{r.factoryCode} AND s.report_id=#{r.id}
			    GROUP BY s.task_id
			)
			SELECT EXISTS(SELECT 1 FROM expected) AND NOT EXISTS (
			    SELECT 1 FROM expected e FULL JOIN used u ON e.task_id=u.task_id
			    WHERE e.task_id IS NULL OR u.quantity IS DISTINCT FROM #{amount}
			)
			""")
	boolean allocated(@Param("r") MesTaskReportEntity report, @Param("request") long request,
			@Param("fingerprint") String fingerprint, @Param("amount") BigDecimal amount);

	/** 已批准的原申请按实际份额回读，各阶段的件数不能跨阶段相加。 */
	@Select("""
			SELECT task_id::text AS "taskId", withdrawal_version AS "withdrawalVersion", quantity
			FROM mom_mes.mes_inspected_correction_share
			WHERE tenant_id=#{a.tenantId} AND factory_code=#{a.factoryCode} AND report_id=#{a.reportId} AND request_id=#{a.id}
			ORDER BY task_id, withdrawal_version
			""")
	List<ReturnAllocation> allocations(@Param("a") MesReportReverseRequestEntity application);

	/** 按原申请和原签收记账，与报工、库存和批准状态一并提交。 */
	@Insert("""
			INSERT INTO mom_mes.mes_inspected_correction_share
			    (tenant_id,factory_code,report_id,request_id,task_id,withdrawal_version,quantity)
			VALUES (#{r.tenantId},#{r.factoryCode},#{r.id},#{request},#{task},#{version},#{quantity})
			""")
	int use(@Param("r") MesTaskReportEntity report, @Param("request") long request, @Param("task") long task,
			@Param("version") int version, @Param("quantity") int quantity);
}
