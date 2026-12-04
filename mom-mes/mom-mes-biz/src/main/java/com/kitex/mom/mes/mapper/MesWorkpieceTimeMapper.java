package com.kitex.mom.mes.mapper;

import com.kitex.mom.mes.entity.MesWorkpieceTimeIntervalEntity;
import com.kitex.mom.mes.entity.MesWorkpieceTimeOperationEntity;
import com.kitex.mom.mes.entity.MesWorkpieceTimeSessionEntity;
import org.apache.ibatis.annotations.*;

import java.time.LocalDateTime;
import java.util.List;

/**
 * SQL逐项带认证租户和工厂；原号锁必须先于原回执查询，避免会话缓存空结果。
 */
@Mapper
public interface MesWorkpieceTimeMapper {

    @Select("SELECT (CASE WHEN to_regclass('mom_mes.mes_workpiece_task_birth') IS NULL THEN 0 ELSE 1 END) "
            + "+ (CASE WHEN to_regclass('mom_mes.mes_workpiece_entry_source') IS NULL THEN 0 ELSE 1 END)")
    int entryTableCount();

    @Select("SELECT mom_mes.mom_workpiece_entry_ready_v1()")
    Boolean entryReady();

    record EntryRow(String tenantId, String factoryCode, String arrangeId, String sessionId,
                    String operationId, String raw, String fingerprint, String receiptJson, String requestHash) {}

    @Select("<script>SELECT CAST(e.tenant_id AS varchar),e.factory_code,CAST(e.arrange_id AS varchar),"
            + "CAST(e.session_id AS varchar),CAST(e.operation_id AS varchar),e.entry_raw,e.fingerprint,o.receipt_json,o.request_hash "
            + "FROM mom_mes.mes_workpiece_entry_source e LEFT JOIN mom_mes.mes_workpiece_time_operation o ON o.id=e.operation_id "
            + "AND o.tenant_id=e.tenant_id AND o.factory_code=e.factory_code AND o.arrange_id=e.arrange_id "
            + "AND o.session_id=e.session_id AND o.action='START' AND o.del_flag='0' "
            + "WHERE e.tenant_id=#{tenant} AND e.factory_code=#{factory} AND e.arrange_id=#{arrange} "
            + "AND e.session_id IN <foreach collection='sessions' item='id' open='(' separator=',' close=')'>#{id}</foreach> "
            + "ORDER BY e.session_id</script>")
    List<EntryRow> entrySources(@Param("tenant") Long tenant, @Param("factory") String factory,
                               @Param("arrange") Long arrange, @Param("sessions") List<Long> sessions);

    @Select("SELECT mom_mes.mom_workpiece_time_ready()")
    Boolean ready();

    /**
     * 识别完整可调用的轮次目录。0 为原库、1 为新库、-1 为缺列、列类型异常或函数授权不可见。
     */
    @Select("""
            SELECT CASE WHEN c.columns_found=0 THEN 0
                WHEN c.columns_found=2 AND c.valid_columns=2 AND EXISTS (
                      SELECT 1 FROM information_schema.routines
                      WHERE lower(routine_schema)='mom_mes' AND lower(routine_name)='piece_rework_worktime_scope_465'
                ) THEN 1 ELSE -1 END
            FROM (
              SELECT count(*) AS columns_found, sum(CASE
                        WHEN lower(column_name)='completion_version' AND lower(data_type)='integer' THEN 1
                        WHEN lower(column_name)='attempt_entry_segment_id' AND lower(data_type)='bigint' THEN 1
                        ELSE 0 END) AS valid_columns
              FROM information_schema.columns
              WHERE lower(table_schema)='mom_mes' AND lower(table_name)='mes_workpiece_time_session'
                AND lower(column_name) IN ('completion_version','attempt_entry_segment_id')
            ) c
            """)
    int reworkAttemptSchema();

    /** 读取实际工厂派工的可办轮次、原件和本人复工区间。 */
    @Select("SELECT mom_mes.piece_rework_worktime_scope_465(#{tenant},#{factory},#{arrange})::text")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    String attemptScope(@Param("tenant") Long tenant, @Param("factory") String factory,
            @Param("arrange") Long arrange);

    @Select("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(CONCAT('MES_WORKPIECE_TIME:', #{key}), 0))")
    Integer lockRequest(@Param("key") String key);

    @Select("SELECT * FROM mom_mes.mes_workpiece_time_operation WHERE tenant_id=#{tenant} "
            + "AND factory_code=#{factory} AND request_id=#{request} AND del_flag='0'")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    MesWorkpieceTimeOperationEntity operation(@Param("tenant") Long tenant, @Param("factory") String factory,
                                              @Param("request") String request);

    @Select("SELECT * FROM mom_mes.mes_workpiece_time_session WHERE tenant_id=#{tenant} AND factory_code=#{factory} "
            + "AND arrange_id=#{arrange} AND identifier_type=#{type} AND identifier=#{identifier} AND del_flag='0' FOR UPDATE NOWAIT")
    MesWorkpieceTimeSessionEntity session(@Param("tenant") Long tenant, @Param("factory") String factory,
                                          @Param("arrange") Long arrange, @Param("type") String type, @Param("identifier") String identifier);

    /** 只有同一轮次的同件会话可被新动作写入。 */
    @Select("""
            SELECT * FROM mom_mes.mes_workpiece_time_session
            WHERE tenant_id=#{tenant} AND factory_code=#{factory} AND arrange_id=#{arrange}
              AND identifier_type=#{type} AND identifier=#{identifier} AND completion_version=#{version}
              AND del_flag='0' FOR UPDATE NOWAIT
            """)
    MesWorkpieceTimeSessionEntity sessionAtVersion(@Param("tenant") Long tenant,
            @Param("factory") String factory, @Param("arrange") Long arrange,
            @Param("type") String type, @Param("identifier") String identifier, @Param("version") int version);

    @Select("SELECT * FROM mom_mes.mes_workpiece_time_session WHERE tenant_id=#{tenant} AND factory_code=#{factory} "
            + "AND arrange_id=#{arrange} AND status IN ('RUNNING','PAUSED') AND del_flag='0' AND id>#{after} "
            + "ORDER BY id LIMIT 1000 FOR UPDATE NOWAIT")
    List<MesWorkpieceTimeSessionEntity> lockSessions(@Param("tenant") Long tenant, @Param("factory") String factory,
                                                     @Param("arrange") Long arrange, @Param("after") Long after);

    @Select("SELECT * FROM mom_mes.mes_workpiece_time_session WHERE tenant_id=#{tenant} AND factory_code=#{factory} "
            + "AND arrange_id=#{arrange} AND del_flag='0' ORDER BY CASE WHEN status='FINISHED' THEN 1 ELSE 0 END,id DESC "
            + "LIMIT 100 OFFSET #{offset}")
    List<MesWorkpieceTimeSessionEntity> sessions(@Param("tenant") Long tenant, @Param("factory") String factory,
                                                 @Param("arrange") Long arrange, @Param("offset") Long offset);

    @Select("SELECT COUNT(*) FROM mom_mes.mes_workpiece_time_session WHERE tenant_id=#{tenant} AND factory_code=#{factory} "
            + "AND arrange_id=#{arrange} AND del_flag='0'")
    long sessionTotal(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("arrange") Long arrange);

    /** 区间可独立翻页，直接投影原会话轮次。历史库尚无该列时按原轮查询。 */
    @Select("""
            SELECT i.*,coalesce((to_jsonb(s)->>'completion_version')::integer,0) AS completion_version
            FROM mom_mes.mes_workpiece_time_interval i
            JOIN mom_mes.mes_workpiece_time_session s
              ON (s.tenant_id,s.factory_code,s.arrange_id,s.id)=(i.tenant_id,i.factory_code,i.arrange_id,i.session_id)
            WHERE i.tenant_id=#{tenant} AND i.factory_code=#{factory} AND i.arrange_id=#{arrange} AND i.del_flag='0'
            ORDER BY i.id DESC LIMIT 200 OFFSET #{offset}
            """)
    List<MesWorkpieceTimeIntervalEntity> intervals(@Param("tenant") Long tenant, @Param("factory") String factory,
                                                   @Param("arrange") Long arrange, @Param("offset") Long offset);

    @Select("SELECT COUNT(*) FROM mom_mes.mes_workpiece_time_interval WHERE tenant_id=#{tenant} AND factory_code=#{factory} "
            + "AND arrange_id=#{arrange} AND del_flag='0'")
    long intervalTotal(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("arrange") Long arrange);

    @Select("SELECT * FROM mom_mes.mes_workpiece_time_interval WHERE tenant_id=#{tenant} AND factory_code=#{factory} "
            + "AND session_id=#{session} AND status='OPEN' AND del_flag='0' ORDER BY id LIMIT 2 FOR UPDATE NOWAIT")
    List<MesWorkpieceTimeIntervalEntity> openIntervals(@Param("tenant") Long tenant, @Param("factory") String factory,
                                                       @Param("session") Long session);

    @Select("<script>SELECT COUNT(*) FROM mom_mes.mes_task_report WHERE tenant_id=#{tenant} AND factory_code=#{factory} "
            + "AND transfer_code=#{identifier} AND task_code &lt;&gt; #{task} AND del_flag='0' "
            + "</script>")
    long knownSnConflicts(@Param("tenant") Long tenant, @Param("factory") String factory,
                          @Param("task") String task, @Param("identifier") String identifier);

    @Select("<script>SELECT COUNT(*) FROM mom_mes.mes_workpiece_time_session WHERE tenant_id=#{tenant} AND factory_code=#{factory} "
            + "AND identifier_type='SN' AND identifier=#{identifier} AND del_flag='0' "
            + "AND (task_code &lt;&gt; #{task} OR (arrange_id &lt;&gt; #{arrange} AND status &lt;&gt; 'FINISHED'))</script>")
    long knownSessionConflicts(@Param("tenant") Long tenant, @Param("factory") String factory,
                               @Param("task") String task, @Param("arrange") Long arrange, @Param("identifier") String identifier);

    /** 只给已经核验的原来源工单让出历史同码；其他生产归属仍冲突。 */
    @Select("""
            SELECT count(*) FROM mom_mes.mes_task_report
            WHERE tenant_id=#{tenant} AND factory_code=#{factory} AND transfer_code=#{identifier}
              AND task_code IS DISTINCT FROM #{task} AND task_code IS DISTINCT FROM #{originalTask} AND del_flag='0'
            """)
    long resumedSnConflicts(@Param("tenant") Long tenant, @Param("factory") String factory,
            @Param("task") String task, @Param("originalTask") String originalTask,
            @Param("identifier") String identifier);

    /** 允许来源工单的已结束记录；其他派工及其他旧轮的仍活动同码会话继续拒绝。 */
    @Select("""
            SELECT count(*) FROM mom_mes.mes_workpiece_time_session
            WHERE tenant_id=#{tenant} AND factory_code=#{factory} AND identifier_type='SN'
              AND identifier=#{identifier} AND del_flag='0'
              AND ((task_code IS DISTINCT FROM #{task} AND task_code IS DISTINCT FROM #{originalTask})
                   OR (status IS DISTINCT FROM 'FINISHED'
                       AND (arrange_id IS DISTINCT FROM #{arrange} OR completion_version IS DISTINCT FROM #{version})))
            """)
    long resumedSessionConflicts(@Param("tenant") Long tenant, @Param("factory") String factory,
            @Param("task") String task, @Param("originalTask") String originalTask, @Param("arrange") Long arrange,
            @Param("version") int version, @Param("identifier") String identifier);

    /** 新轮附带版本；尚未安装扩展时仍使用原列。启动区间由数据库按实际复工补入本轮。 */
    @Insert("""
            <script>
            INSERT INTO mom_mes.mes_workpiece_time_session(
                id,tenant_id,factory_code,arrange_id,arrange_code,task_code,produce_task_code,identifier,
                identifier_type,worker_code,device_code,status,pause_source,version_no,capture_basis,del_flag
                <if test="completionVersion != null">,completion_version</if>)
            VALUES(#{id},#{tenantId},#{factoryCode},#{arrangeId},#{arrangeCode},#{taskCode},#{produceTaskCode},
                #{identifier},#{identifierType},#{workerCode},#{deviceCode},#{status},#{pauseSource},
                #{versionNo},#{captureBasis},'0'<if test="completionVersion != null">,#{completionVersion}</if>)
            </script>
            """)
    int insertSession(MesWorkpieceTimeSessionEntity row);

    @Update("UPDATE mom_mes.mes_workpiece_time_session SET status=#{row.status},pause_source=#{row.pauseSource},"
            + "version_no=#{row.versionNo} WHERE id=#{row.id} AND tenant_id=#{row.tenantId} AND factory_code=#{row.factoryCode} "
            + "AND version_no=#{before} AND del_flag='0'")
    int changeSession(@Param("row") MesWorkpieceTimeSessionEntity row, @Param("before") Long before);

    @Insert("INSERT INTO mom_mes.mes_workpiece_time_interval(id,tenant_id,factory_code,session_id,arrange_id,arrange_code,task_code,"
            + "produce_task_code,identifier,identifier_type,worker_code,device_code,kind,start_time,end_time,status,reason_code,del_flag) "
            + "VALUES(#{id},#{tenantId},#{factoryCode},#{sessionId},#{arrangeId},#{arrangeCode},#{taskCode},#{produceTaskCode},#{identifier},"
            + "#{identifierType},#{workerCode},#{deviceCode},#{kind},#{startTime},#{endTime},#{status},#{reasonCode},'0')")
    int insertInterval(MesWorkpieceTimeIntervalEntity row);

    @Update("UPDATE mom_mes.mes_workpiece_time_interval SET end_time=#{ended},status='CLOSED' WHERE id=#{id} "
            + "AND tenant_id=#{tenant} AND factory_code=#{factory} AND status='OPEN' AND del_flag='0' AND start_time <= #{ended}")
    int closeInterval(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("id") Long id,
                      @Param("ended") LocalDateTime ended);

    @Insert("INSERT INTO mom_mes.mes_workpiece_time_operation(id,tenant_id,factory_code,request_id,request_hash,session_id,"
            + "arrange_id,actor_id,action,receipt_json,del_flag) VALUES(#{id},#{tenantId},#{factoryCode},#{requestId},#{requestHash},"
            + "#{sessionId},#{arrangeId},#{actorId},#{action},#{receiptJson},'0')")
    int insertOperation(MesWorkpieceTimeOperationEntity row);
}
