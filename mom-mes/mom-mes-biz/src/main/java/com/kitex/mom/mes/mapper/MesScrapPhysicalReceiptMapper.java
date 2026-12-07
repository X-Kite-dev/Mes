package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** 已有实物报废原件的读证及单据归档，不管理产出或库存写入。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface MesScrapPhysicalReceiptMapper {

	/** 读取同厂原单，写入前先锁原单以和撤审串行。 */
	@Select("""
			<script>
			SELECT id, audit_version, status, material_type, source_type, source_reference
			FROM mom_mes.mes_scrap_material
			WHERE (tenant_id,factory_code,id,del_flag)=(#{tenant},#{factory},#{id},'0')
			<if test="lock">FOR UPDATE</if>
			</script>
			""")
	@Options(useCache = false)
	Header source(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("id") Long id,
				@Param("lock") boolean lock);

	/** 按同厂真实原号和精确执行主键查询，保留旧数据歧义。 */
	@Select("""
			SELECT id, quantity
			FROM mom_mes.mes_case_disposition_receipt
			WHERE (tenant_id,factory_code,stage,action,del_flag)=(#{tenant},#{factory},'EXECUTE','SMASH','0')
				AND (id::text=#{reference} OR request_id=#{reference})
			ORDER BY id LIMIT 2
			""")
	@Options(useCache = false)
	List<Candidate> candidates(@Param("tenant") Long tenant, @Param("factory") String factory,
				@Param("reference") String reference);

	/** 使用原处置证据验证本次关联范围、原单位及实物量。 */
	@Select("""
			SELECT mom_mes.manual_scrap_verified_source_543(#{tenant},#{factory},r.id,#{order},#{material},#{unit},r.quantity)::text
			FROM mom_mes.mes_case_disposition_receipt r
			WHERE (r.tenant_id,r.factory_code,r.id,r.stage,r.action,r.del_flag)
				=(#{tenant},#{factory},#{execution},'EXECUTE','SMASH','0')
				AND EXISTS (
					SELECT 1 FROM mom_mes.mes_task t
					WHERE (t.id,t.tenant_id,t.factory_code,t.code,t.mat_code,t.del_flag)
						=(#{task},#{tenant},#{factory},#{order},#{material},'0')
					AND NOT EXISTS (
						SELECT 1 FROM mom_mes.mes_task other
						WHERE (other.tenant_id,other.factory_code,other.code)=(t.tenant_id,t.factory_code,t.code)
							AND other.id<>t.id
					)
				)
			""")
	@Options(useCache = false)
	String verified(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("execution") Long execution,
				@Param("task") Long task, @Param("order") String order, @Param("material") String material, @Param("unit") String unit);

	/** 原单已关联的实物回执。 */
	@Select("""
			SELECT execution_id, quantity, proof::text AS proof, linked_at, actor_account
			FROM mom_mes.mes_manual_scrap_physical_link
			WHERE (tenant_id,factory_code,scrap_id)=(#{tenant},#{factory},#{id})
			ORDER BY linked_at, execution_id
			""")
	@Options(useCache = false)
	List<Link> links(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("id") Long id);

	/** 撤审前确认当前原单是否已经有实际扣减的永久关联。 */
	@Select("""
			SELECT EXISTS (SELECT 1 FROM mom_mes.mes_manual_scrap_physical_link
				WHERE (tenant_id,factory_code,scrap_id)=(#{tenant},#{factory},#{id}))
			""")
	boolean hasLink(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("id") Long id);

	/** 同一执行原件只能关联一次；并发争用交给唯一约束和正式状态回读。 */
	@Insert("""
			INSERT INTO mom_mes.mes_manual_scrap_physical_link (
				tenant_id,factory_code,scrap_id,audit_event_id,execution_id,quantity,proof,actor_id,actor_account
			) VALUES (#{tenant},#{factory},#{id},#{audit},#{execution},#{quantity},CAST(#{proof} AS jsonb),#{actor},#{account})
			ON CONFLICT (tenant_id,factory_code,execution_id) DO NOTHING
			""")
	int attach(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("id") Long id,
				@Param("audit") Long audit, @Param("execution") Long execution, @Param("quantity") BigDecimal quantity,
				@Param("proof") String proof, @Param("actor") Long actor, @Param("account") String account);

	/** 原单审核及操作适用性。 */
	record Header(Long id, Integer auditVersion, String status, String materialType, String sourceType, String sourceReference) {
	}

	/** 原现场执行身份及实物量。 */
	record Candidate(Long id, BigDecimal quantity) {
	}

	/** 已归档的实物执行原件、本次关联时刻和实名账号。 */
	record Link(Long executionId, BigDecimal quantity, String proof, LocalDateTime linkedAt, String actorAccount) {
	}
}
