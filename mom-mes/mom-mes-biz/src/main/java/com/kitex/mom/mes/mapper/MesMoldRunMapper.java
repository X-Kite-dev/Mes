package com.kitex.mom.mes.mapper;

import com.kitex.mom.mes.dto.MesMoldRunDTO.Defect;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 模具生产段永久原件及原报工当前状态的持久化查询。 */
@Mapper
public interface MesMoldRunMapper {

	/** 带实际良品原账状态的完整回执，冲销时保留首次报工事实。 */
	String RECEIPT_VIEW = """
			SELECT jsonb_build_object('original', m.original_receipt,
			    'goodStatus', r.status, 'effectiveGoodQuantity', trim_scale(r.effective_report_num)::text)::text
			FROM mom_mes.mes_mold_run_507 m
			LEFT JOIN mom_mes.mes_task_report r
			    ON (r.id, r.tenant_id, r.factory_code) = (m.good_report_id, m.tenant_id, m.factory_code)
			    AND r.del_flag = '0'
			""";

	/** 同时检查实际原件和撤回原号的不可变守卫。 */
	@Select("""
			SELECT count(*) = 4 FROM pg_catalog.pg_trigger
			WHERE (tgrelid, tgname) IN (
			    (to_regclass('mom_mes.mes_mold_run_507'), 'trg_mes_mold_run_guard_507'),
			    (to_regclass('mom_mes.mes_mold_run_507'), 'trg_mes_mold_run_truncate_507'),
			    (to_regclass('mom_mes.mes_mold_run_cancel_507'), 'trg_mes_mold_run_cancel_507'),
			    (to_regclass('mom_mes.mes_mold_run_cancel_507'), 'trg_mes_mold_run_cancel_truncate_507')
			)
			  AND tgenabled = 'A'
			""")
	boolean installed();

	/** 请求锁先于生产段锁，原生报工请求锁和工单锁在后。 */
	@Select("SELECT pg_try_advisory_xact_lock(hashtextextended(#{scopeKey}, 0))")
	boolean lock(@Param("scopeKey") String scopeKey);

	/** 当前工厂有效不良品项。分类、未启用项和重复码不能进入本次报工。 */
	@Select("""
			SELECT bad_code AS code, min(bad_name) AS name
			FROM mom_mdm.mdm_bad_config
			WHERE tenant_id = #{tenant} AND factory_code = #{factory}
			  AND del_flag = '0' AND bad_type = 'ITEM' AND status = '1'
			  AND nullif(btrim(bad_code), '') IS NOT NULL
			GROUP BY bad_code HAVING count(*) = 1
			ORDER BY bad_code
			""")
	List<Defect> defects(@Param("tenant") long tenant, @Param("factory") String factory);

	/** 只在本厂定位是否已有同一现实生产段原号。 */
	@Select("""
			SELECT request_id FROM mom_mes.mes_mold_run_507
			WHERE (tenant_id, factory_code, run_code) = (#{tenant}, #{factory}, #{runCode})
			""")
	String runRequest(@Param("tenant") long tenant, @Param("factory") String factory, @Param("runCode") String runCode);

	/** 在共同原号锁内区分首次入账和已永久撤回，核完整原正文与实际入口。 */
	@Select("""
			SELECT jsonb_build_object('fingerprint', command_fingerprint, 'channel', report_channel, 'cancelled', false)::text
			FROM mom_mes.mes_mold_run_507
			WHERE (tenant_id, factory_code, request_id) = (#{tenant}, #{factory}, #{requestId})
			UNION ALL
			SELECT jsonb_build_object('fingerprint', command_fingerprint, 'channel', report_channel, 'cancelled', true)::text
			FROM mom_mes.mes_mold_run_cancel_507
			WHERE (tenant_id, factory_code, request_id) = (#{tenant}, #{factory}, #{requestId})
			""")
	String originalCommand(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("requestId") String requestId);

	/** 原号尚未受理时由原作业员永久撤回。后续再按旧原号提交由数据库拦截。 */
	@Insert("""
			INSERT INTO mom_mes.mes_mold_run_cancel_507 (
			    tenant_id, factory_code, arrange_id, request_id, actor_id, report_channel, command_fingerprint
			) VALUES (#{tenant}, #{factory}, #{arrange}, #{request}, #{actor}, #{channel}, #{fingerprint})
			""")
	int cancel(@Param("tenant") long tenant, @Param("factory") String factory, @Param("arrange") long arrange,
			@Param("request") String request, @Param("actor") long actor, @Param("channel") String channel,
			@Param("fingerprint") String fingerprint);

	/** 已出账的原号可在停机、完工或纠正之后继续回读。 */
	@Select(RECEIPT_VIEW + """
			WHERE (m.tenant_id, m.factory_code, m.request_id) = (#{tenant}, #{factory}, #{requestId})
			""")
	String receipt(@Param("tenant") long tenant, @Param("factory") String factory, @Param("requestId") String requestId);

	/** 本工厂按派工和生产段编号查找正式原件。 */
	@Select(RECEIPT_VIEW + """
			WHERE (m.tenant_id, m.factory_code, m.arrange_id, m.run_code) = (#{tenant}, #{factory}, #{arrangeId}, #{runCode})
			""")
	String receiptByRun(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("arrangeId") long arrangeId, @Param("runCode") String runCode);

	/** 精确判断本厂此派工是否有正式生产段，读取入口不加载报工凭证。 */
	@Select("""
			SELECT EXISTS (
			    SELECT 1 FROM mom_mes.mes_mold_run_507 m
			    WHERE (m.tenant_id, m.factory_code, m.arrange_id) = (#{tenant}, #{factory}, #{arrangeId})
			)
			""")
	boolean hasHistory(@Param("tenant") long tenant, @Param("factory") String factory, @Param("arrangeId") long arrangeId);

	/** 读取实际派工最新的 20 笔，早期记录仍能按原生产段编号查询。 */
	@Select(RECEIPT_VIEW + """
			WHERE (m.tenant_id, m.factory_code, m.arrange_id) = (#{tenant}, #{factory}, #{arrangeId})
			ORDER BY m.id DESC
			LIMIT 20
			""")
	List<String> recent(@Param("tenant") long tenant, @Param("factory") String factory, @Param("arrangeId") long arrangeId);

	/** 必须在实际原生报工事务内写入，数据库逐份复核原报工和数量。 */
	@Insert("""
			INSERT INTO mom_mes.mes_mold_run_507 (
			    id, tenant_id, factory_code, arrange_id, request_id, run_code, actor_id, report_channel,
			    command_fingerprint, good_report_id, original_receipt
			) VALUES (
			    #{id}, #{tenant}, #{factory}, #{arrange}, #{request}, #{runCode}, #{actor}, #{channel},
			    #{fingerprint}, #{goodReportId,jdbcType=BIGINT}, CAST(#{receipt} AS jsonb)
			)
			""")
	int insert(@Param("id") long id, @Param("tenant") long tenant, @Param("factory") String factory,
			@Param("arrange") long arrange, @Param("request") String request, @Param("runCode") String runCode,
			@Param("actor") long actor, @Param("channel") String channel, @Param("fingerprint") String fingerprint,
			@Param("goodReportId") Long goodReportId, @Param("receipt") String receipt);
}
