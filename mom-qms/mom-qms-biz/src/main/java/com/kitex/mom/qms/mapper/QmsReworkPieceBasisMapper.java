package com.kitex.mom.qms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 逐件返工准备凭证。所有查询按实际组织、原任务和原样本定位，写入按原指纹防重。 */
@Mapper
@InterceptorIgnore(tenantLine = "true")
public interface QmsReworkPieceBasisMapper {

	/** 版本较早的环境仍按原判定事件严格匹配。 */
	@Select("SELECT to_regprocedure('mom_qms.only_sibling_reworks_456(bigint,text,bigint,bigint,bigint,text,bigint,text)') IS NOT NULL")
	boolean siblingChecksInstalled();

	/** 两版判定之间只能有同任务其他实物的正式返工，本件报工和原实名样本不变。 */
	@Select("SELECT mom_qms.only_sibling_reworks_456(#{tenant},#{factory},#{task},#{report},#{prior},#{priorHash},#{head},#{headHash})")
	boolean onlySiblingReworks(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("task") long task, @Param("report") long report, @Param("prior") long prior,
			@Param("priorHash") String priorHash, @Param("head") long head, @Param("headHash") String headHash);


	/**
	 * @param payload 确认时的生产与质量原文
	 * @param fingerprint 原文摘要
	 * @param actorId 确认人员主键文本
	 * @param confirmedAt 数据库记录的确认时刻
	 */
	record Saved(String payload, String fingerprint, String actorId, java.time.OffsetDateTime confirmedAt) {
	}

	/** 兼容尚未启用第 451 节的工厂，检查凭证版本和持久化保护。 */
	@Select("""
			SELECT count(*) = 2 FROM pg_catalog.pg_trigger
			WHERE tgrelid = to_regclass('mom_qms.qms_rework_piece_basis')
			  AND tgfoid = to_regprocedure('mom_qms.mom_guard_rework_piece_basis_451()')
			  AND tgname IN ('trg_qms_rework_piece_basis_451', 'trg_qms_rework_piece_basis_truncate_451')
			  AND tgenabled IN ('O', 'A')
			  AND obj_description(tgrelid, 'pg_class') = 'QMS_REWORK_PIECE_BASIS_V1'
			""")
	boolean installed();

	/** 查询指定版本或该样本最后一次确认的凭证。原号重试可回读较早版本。 */
	@Select("""
			SELECT payload, fingerprint, actor_id::text AS actor_id, confirmed_at
			FROM mom_qms.qms_rework_piece_basis
			WHERE tenant_id = #{tenant} AND factory_code = #{factory}
			  AND task_id = #{task} AND piece_id = #{piece}
			  AND (CAST(#{fingerprint} AS text) IS NULL OR fingerprint = #{fingerprint})
			ORDER BY confirmed_at DESC, id DESC LIMIT 1
			""")
	Saved saved(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long task,
			@Param("piece") long piece, @Param("fingerprint") String fingerprint);

	/** 只在原质检任务锁内新增确认记录，既有凭证一律保留。 */
	@Insert("""
			INSERT INTO mom_qms.qms_rework_piece_basis
			    (tenant_id, factory_code, task_id, piece_id, actor_id, fingerprint, payload)
			VALUES (#{tenant}, #{factory}, #{task}, #{piece}, #{actor}, #{fingerprint}, #{payload})
			""")
	int insert(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long task,
			@Param("piece") long piece, @Param("actor") long actor, @Param("fingerprint") String fingerprint,
			@Param("payload") String payload);
}
