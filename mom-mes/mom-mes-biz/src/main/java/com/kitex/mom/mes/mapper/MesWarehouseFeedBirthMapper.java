package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.common.data.datascope.MomBaseMapper;
import com.kitex.mom.mes.entity.MesWarehouseFeedBirthEntity;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * 投料出生实际目录及完整原行读取；显式组织条件不能被软删除隐藏耗尽源。
 */
@Mapper
public interface MesWarehouseFeedBirthMapper extends MomBaseMapper<MesWarehouseFeedBirthEntity> {
	/** 按同工厂原OUT汇总已入账撤料，逐来源范围不能只使用整笔投料的净额。 */
	@Select("""
			SELECT outflow_id, sum(quantity) AS quantity FROM mom_mes.mes_feed_withdrawal_request
			WHERE tenant_id=#{tenant} AND factory_code=#{factory} AND feed_id=#{feed} AND status='POSTED'
			GROUP BY outflow_id
			""")
	List<ReturnedSource> postedSources(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("feed") Long feed);

	/**
	 * @param outflowId 首次投料来源的真实出库流水主键
	 * @param quantity 已按原单位撤回该来源的累计数量
	 */
	record ReturnedSource(Long outflowId, java.math.BigDecimal quantity) {
	}

    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("SELECT \"mom_mes\".mom_feed_birth_ready_260()")
    Boolean ready();

    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("""
            SELECT CASE WHEN birth_version IS NULL THEN 'HISTORICAL_UNPROVEN' ELSE 'BIRTH_REQUIRED' END
            FROM "mom_mes".mes_warehouse_feed
            WHERE id=#{feedId} AND tenant_id=#{tenant} AND factory_code=#{factory}
            """)
    String sourceState(@Param("feedId") Long feedId, @Param("tenant") Long tenant,
                       @Param("factory") String factory);

    /**
     * 父工单和派工已经锁定；这里保留DB完整原字符串，包括微秒和所有原属性。
     */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("""
            SELECT (to_jsonb(f)-ARRAY['used_num','is_lock','update_by','update_time',
                'birth_version','birth_created_xid'])::text AS "feedSnapshot",
                t.bom_snapshot AS "bomSnapshot",to_jsonb(a)::text AS "arrangeSnapshot",
                a.actual_worksite_code AS "receivingWorksiteCode"
            FROM "mom_mes".mes_warehouse_feed f
            JOIN "mom_mes".mes_task t ON t.id=#{taskId} AND t.tenant_id=f.tenant_id
                AND t.factory_code=f.factory_code AND t.code=f.task_code
            JOIN "mom_mes".mes_task_arrange a ON a.id=#{arrangeId} AND a.tenant_id=f.tenant_id
                AND a.factory_code=f.factory_code AND a.task_code=f.task_code
                AND a.code=f.arrange_code AND a.produce_task_code=f.produce_task_code
            WHERE f.id=#{feedId} AND f.tenant_id=#{tenant} AND f.factory_code=#{factory}
                AND f.birth_version='MES_FEED_BIRTH_V1' AND f.birth_created_xid=txid_current()
            """)
    Map<String, Object> facts(@Param("feedId") Long feedId, @Param("taskId") Long taskId,
                              @Param("arrangeId") Long arrangeId, @Param("tenant") Long tenant,
                              @Param("factory") String factory);

	/**
	 * 用同事务首次投料的操作人和投料时间写出生主账，保留原证据全文及指纹，避免通用审计填充覆盖。
	 *
	 * @param feedId 当前事务首次写入的投料主键
	 * @param tenant 当前实际租户主键
	 * @param factory 当前实际工厂编码
	 * @param evidenceSnapshot 已核定的出生主账及全部逐源证据原文
	 * @param evidenceFingerprint 原文的版本域指纹
	 * @return 写入行数，来源不属于当前组织及首次投料事务时为零
	 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Insert("""
			WITH original AS (
			    SELECT CAST(#{evidenceSnapshot} AS text) AS raw
			), evidence AS (
			    SELECT raw, CAST(raw AS jsonb) AS document
			    FROM original
			)
			INSERT INTO "mom_mes".mes_warehouse_feed_birth
			    (id, tenant_id, factory_code, feed_id, actor_id, task_id, arrange_id,
			     quantity, unit, receiving_worksite_code, feed_snapshot, bom_snapshot, arrange_snapshot,
			     source_count, evidence_version, evidence_snapshot, evidence_fingerprint,
			     status, create_by, create_time, del_flag)
			SELECT (e.document->>'id')::bigint, f.tenant_id, f.factory_code, f.id,
			    (e.document->>'actorId')::bigint, (e.document->>'taskId')::bigint,
			    (e.document->>'arrangeId')::bigint, (e.document->>'quantity')::numeric,
			    e.document->>'unit', e.document->>'receivingWorksiteCode',
			    e.document->>'feedSnapshot', e.document->>'bomSnapshot', e.document->>'arrangeSnapshot',
			    jsonb_array_length(e.document->'lines'), 'MES_FEED_BIRTH_V1', e.raw, #{evidenceFingerprint},
			    'RECORDED', f.feed_person_code, f.feed_time, '0'
			FROM evidence e
			JOIN "mom_mes".mes_warehouse_feed f ON f.id = #{feedId}
			    AND f.tenant_id = #{tenant} AND f.factory_code = #{factory}
			    AND f.birth_version = 'MES_FEED_BIRTH_V1' AND f.birth_created_xid = txid_current()
			""")
	int insertRecordedBirth(@Param("feedId") Long feedId, @Param("tenant") Long tenant,
			@Param("factory") String factory, @Param("evidenceSnapshot") String evidenceSnapshot,
			@Param("evidenceFingerprint") String evidenceFingerprint);

    /**
     * 一次读取本次真实feeding全集；历史无关联流水不被猜测认领。
     */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("""
            SELECT f.id::text AS "outflowId",m.stock_id::text AS "stockId",
                m.proof_key AS "mutationKey",f.operate_num::text AS "quantity",
                f.mat_unit AS "unit",m.before_snapshot::text AS "sourceSnapshot",
                m.after_snapshot::text AS "afterSnapshot",to_jsonb(f)::text AS "flowSnapshot"
            FROM "mom_mes".mes_warehouse_inout f
            JOIN "mom_mes".mes_feed_stock_mutation m ON m.proof_key=f.stock_out_mutation_key
                AND m.tenant_id=f.tenant_id AND m.factory_code=f.factory_code
                AND m.created_xid=f.stock_out_created_xid
            WHERE f.bill_id=#{feedId} AND f.tenant_id=#{tenant} AND f.factory_code=#{factory}
                AND f.biz_type='feeding' AND f.operate_type='out'
                AND f.stock_out_created_xid=txid_current()
            ORDER BY f.id
            """)
    List<Map<String, Object>> sources(@Param("feedId") Long feedId, @Param("tenant") Long tenant,
                                      @Param("factory") String factory);
}
