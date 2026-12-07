package com.kitex.mom.qms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 按实际组织调用批量返工配置及正式签发账。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface QmsBatchReworkInstructionMapper {

	/** @return 未安装时为空，已安装时为当前实际执行权限 */
	@Select("""
			WITH capability AS (SELECT to_regnamespace('mom_qms') AS schema_id)
			SELECT CASE WHEN schema_id IS NULL THEN NULL
			    WHEN NOT has_schema_privilege(schema_id, 'USAGE') THEN false
			    ELSE has_function_privilege(to_regprocedure(#{signature}), 'EXECUTE') END
			FROM capability
			""")
	@Options(useCache = false)
	Boolean available(@Param("signature") String signature);

	/** @return 本实际工厂每道工序当前批量返工策略 */
	@Select("SELECT CAST(mom_qms.batch_rework_policies_568(#{tenant},#{factory}) AS text)")
	String policies(@Param("tenant") long tenant, @Param("factory") String factory);

	/** 按原版本和实际维护人保存工序批量直批设置。 */
	@Select(value = """
			SELECT CAST(mom_qms.save_batch_rework_policy_568(#{tenant},#{factory},#{process},#{revision},
				#{direct},#{actor}) AS text)
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String save(@Param("tenant") long tenant, @Param("factory") String factory, @Param("process") String process,
			@Param("revision") long revision, @Param("direct") boolean direct, @Param("actor") long actor);

	/** 只在原任务及原批量申请范围内回查签发履历。 */
	@Select("""
			SELECT CAST(mom_qms.batch_rework_instruction_568(#{tenant},#{factory},#{task},CAST(#{basis} AS uuid)) AS text)
			""")
	@Options(useCache = false)
	String read(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long task,
			@Param("basis") String basis);

	/** 从已接收的原实物、配置版本与实际签发人保存指令。 */
	@Select(value = """
			SELECT CAST(mom_qms.sign_batch_rework_instruction_568(#{tenant},#{factory},#{task},CAST(#{basis} AS uuid),
				CAST(#{action} AS uuid),#{actor},#{reason}) AS text)
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String sign(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long task,
			@Param("basis") String basis, @Param("action") String action, @Param("actor") long actor,
			@Param("reason") String reason);

	/** 按原动作号保存撤签，不覆盖首次签发原件。 */
	@Select(value = """
			SELECT CAST(mom_qms.revoke_batch_rework_instruction_568(#{tenant},#{factory},#{task},CAST(#{basis} AS uuid),
				CAST(#{action} AS uuid),#{actor},#{reason}) AS text)
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String revoke(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long task,
			@Param("basis") String basis, @Param("action") String action, @Param("actor") long actor,
			@Param("reason") String reason);

	/** 仅对自动全检原任务查证可否登记原生批量返工不合格品单。 */
	@Select("SELECT mom_qms.is_batch_rework_case_568(#{tenant},#{factory},#{task},#{quantity})")
	@Options(useCache = false)
	Boolean nativeCase(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long task,
			@Param("quantity") java.math.BigDecimal quantity);

	/** 安装能力核实后才读新增字段，避免升级前的公共 NCR 实体查询依赖新字段。 */
	@Select("""
			SELECT batch_rework_source FROM mom_qms.qms_bad_info
			WHERE (tenant_id,factory_code,id,del_flag)=(#{tenant},#{factory},#{id},'0')
			""")
	@Options(useCache = false)
	Boolean nativeOwner(@Param("tenant") long tenant, @Param("factory") String factory, @Param("id") long id);
}
