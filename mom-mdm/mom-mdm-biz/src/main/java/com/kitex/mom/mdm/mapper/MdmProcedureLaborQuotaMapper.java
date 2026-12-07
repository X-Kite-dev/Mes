package com.kitex.mom.mdm.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.mom.mdm.dto.MdmProcedureLaborQuotaDTO;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.Map;

/** 工序定额维护使用的限定读写，租户和工厂均由上层已授权的实际组织传入。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface MdmProcedureLaborQuotaMapper {

	/** 读取同组织唯一原工序的工时原值。维护须先锁此行，与工程采集使用相同锁。 */
	@Select("""
			<script>
			SELECT jsonb_build_object(
				'activityBasicBatch', p.activity_basic_batch, 'batchUnit', p.batch_unit,
				'setupTime', p.setup_time, 'setupTimeUnit', p.setup_time_unit,
				'manualProcessingTime', p.manual_processing_time, 'manualProcessingTimeUnit', p.manual_processing_time_unit,
				'machineProcessingTime', p.machine_processing_time, 'machineProcessingTimeUnit', p.machine_processing_time_unit,
				'disassemblyTime', p.disassembly_time, 'disassemblyTimeUnit', p.disassembly_time_unit)::text
			FROM mom_mdm.mdm_procedure p
			WHERE p.tenant_id = #{tenant} AND p.factory_code = #{factory} AND p.id = #{procedureId} AND p.del_flag = '0'
				AND (SELECT COUNT(*) FROM mom_mdm.mdm_procedure other
					WHERE other.tenant_id = p.tenant_id AND other.factory_code = p.factory_code
						AND other.process_code = p.process_code AND other.del_flag = '0') = 1
			<if test="lock">FOR UPDATE OF p</if>
			</script>
			""")
	String currentStandard(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("procedureId") Long procedureId, @Param("lock") boolean lock);

	/** 只更新明确提交的工时和单位组合，显式空值随组合清除，旧客户端省略的值不受影响。 */
	@Update("""
			<script>
			UPDATE mom_mdm.mdm_procedure
			<set>
				<if test="changes.containsKey('activityBasicBatch')">
					activity_basic_batch = #{changes.activityBasicBatch,jdbcType=NUMERIC},
					batch_unit = #{changes.batchUnit,jdbcType=VARCHAR},
				</if>
				<if test="changes.containsKey('setupTime')">
					setup_time = #{changes.setupTime,jdbcType=NUMERIC},
					setup_time_unit = #{changes.setupTimeUnit,jdbcType=VARCHAR},
				</if>
				<if test="changes.containsKey('manualProcessingTime')">
					manual_processing_time = #{changes.manualProcessingTime,jdbcType=NUMERIC},
					manual_processing_time_unit = #{changes.manualProcessingTimeUnit,jdbcType=VARCHAR},
				</if>
				<if test="changes.containsKey('machineProcessingTime')">
					machine_processing_time = #{changes.machineProcessingTime,jdbcType=NUMERIC},
					machine_processing_time_unit = #{changes.machineProcessingTimeUnit,jdbcType=VARCHAR},
				</if>
				<if test="changes.containsKey('disassemblyTime')">
					disassembly_time = #{changes.disassemblyTime,jdbcType=NUMERIC},
					disassembly_time_unit = #{changes.disassemblyTimeUnit,jdbcType=VARCHAR},
				</if>
				update_by = #{actor}, update_time = LOCALTIMESTAMP
			</set>
			WHERE tenant_id = #{tenant} AND factory_code = #{factory} AND id = #{procedureId} AND del_flag = '0'
			</script>
			""")
	int updateStandard(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("procedureId") Long procedureId, @Param("actor") String actor,
			@Param("changes") Map<String, Object> changes);

	/** 按原工序和实际组织保存经核验的定额，不改工序内容或已经封存的工程版本。 */
	@Insert("""
			INSERT INTO mom_mdm.mdm_procedure_labor_quota
				(tenant_id, factory_code, procedure_id, setup_people, setup_rule, run_people, run_basis)
			VALUES (#{tenant}, #{factory}, #{procedureId},
				#{quota.setupPeople,jdbcType=INTEGER}, #{quota.setupRule,jdbcType=VARCHAR}, #{quota.runPeople}, #{quota.runBasis})
			ON CONFLICT (tenant_id, factory_code, procedure_id) DO UPDATE
			SET setup_people = EXCLUDED.setup_people, setup_rule = EXCLUDED.setup_rule,
				run_people = EXCLUDED.run_people, run_basis = EXCLUDED.run_basis
			""")
	int save(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("procedureId") Long procedureId, @Param("quota") MdmProcedureLaborQuotaDTO quota);

	/** 明确停用当前定额；无配置时重复停用仍得到空配置。 */
	@Delete("""
			DELETE FROM mom_mdm.mdm_procedure_labor_quota
			WHERE tenant_id = #{tenant} AND factory_code = #{factory} AND procedure_id = #{procedureId}
			""")
	int clear(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("procedureId") Long procedureId);
}
