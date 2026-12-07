package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.mom.mes.dto.MesPieceCustody.Key;
import com.kitex.mom.mes.dto.MesReworkPiecePosting.Receipt;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 车间仅通过原申请及其组织寻址，来源身份由保管单、签发原件与冻结计划共同决定。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface MesPiecePostingMapper {

	/** 未安装逐件过账时，原签发和交接仍可独立使用。 */
	@Select("SELECT to_regprocedure('mom_mes.rework_piece_posting_ready_455()') IS NOT NULL")
	boolean installed();

	/** 确认两域原件约束和定向过账触发器均生效。 */
	@Select("SELECT mom_mes.rework_piece_posting_ready_455()")
	boolean ready();

	/** 从保管原件找生产根锁；历史重试即使实物已判退仍可定位。 */
	@Select("""
			SELECT r.task_code FROM mom_mes.mes_rework_piece_custody c
			JOIN mom_mes.mes_task_report r ON (r.tenant_id,r.factory_code,r.id)=(c.tenant_id,c.factory_code,c.report_id)
			WHERE c.application_id=#{k.applicationId} AND c.tenant_id=#{k.tenantId} AND c.factory_code=#{k.factoryCode}
			  AND c.request_id=#{k.requestId} AND c.canonical=#{k.canonical} AND r.del_flag='0'
			""")
	String task(@Param("k") Key key);

	/** 先登记单件过账，库存及报工同步在此语句内完成。事务提交还须同一计划分录和待发通知。 */
	@Insert("""
			INSERT INTO mom_mes.mes_rework_piece_posting(application_id,tenant_id,factory_code,request_id,canonical,
			    task_id,proof_id,posted_by)
			VALUES (#{k.applicationId},#{k.tenantId},#{k.factoryCode},#{k.requestId},#{k.canonical},#{task},#{proof},#{actor})
			""")
	int insert(@Param("k") Key key, @Param("task") long task, @Param("proof") long proof, @Param("actor") long actor);

	/** 按原号回读，首次事务内尚未生成通知时 planStatus 为空，提交后从原通知读实际状态。 */
	@Select("""
			SELECT p.application_id::text,p.request_id,p.tenant_id::text,p.factory_code,p.canonical,p.report_id::text,
			       p.stock_id::text,p.issue_no,p.allocation_id::text,p.proof_id::text,p.posted_by::text,p.posted_at,o.status AS plan_status
			FROM mom_mes.mes_rework_piece_posting p LEFT JOIN mom_mes.mes_source_quantity_plan_outbox o
			  ON o.tenant_id=p.tenant_id AND o.factory_code=p.factory_code AND o.task_id=p.task_id
			  AND o.request_id='QUALITY-REJECTED:'||p.report_id||':1'
			WHERE p.application_id=#{k.applicationId} AND p.request_id=#{k.requestId} AND p.tenant_id=#{k.tenantId}
			  AND p.factory_code=#{k.factoryCode} AND p.canonical=#{k.canonical}
			""")
	Receipt receipt(@Param("k") Key key);
}
