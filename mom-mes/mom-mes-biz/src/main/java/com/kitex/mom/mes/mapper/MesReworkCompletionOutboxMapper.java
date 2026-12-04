package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.kitex.mom.mes.entity.MesReworkCompletionOutboxEntity;

import org.apache.ibatis.annotations.*;

import java.util.List;

/** 读取已冻结的返工完工原件，并在首笔正式完工时绑定实际生产凭证。 */
@Mapper
public interface MesReworkCompletionOutboxMapper
        extends BaseMapper<MesReworkCompletionOutboxEntity> {
    @Select("SELECT mom_mes.mom_rework_completion_outbox_ready_v1()")
    Integer schemaVersion();

    /** 分段升级时继续允许既有完工协议，新协议安装后才绑定正式逐件原件。 */
    @Select("""
            SELECT to_regprocedure('mom_mes.capture_piece_rework_attempt_459(bigint,text,bigint,bigint)') IS NOT NULL
            """)
    boolean pieceAttemptInstalled();

    /**
     * 以本事务实际返工工单和完工待发主键定位单件、来源计划。返回一笔绑定或普通返工的零。
     */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select(value = """
            SELECT mom_mes.capture_piece_rework_attempt_459(#{tenant}, #{factory}, #{taskId}, #{outboxId})
            """, affectData = true)
    Integer capturePieceAttempt(
            @Param("tenant") Long tenant,
            @Param("factory") String factory,
            @Param("taskId") Long taskId,
            @Param("outboxId") Long outboxId);

    /** @return 当前运行角色已安装且可执行批返工原件留存时为真。 */
    @Options(useCache = false)
    @Select("""
            SELECT coalesce(has_function_privilege(to_regprocedure(
                'mom_mes.capture_batch_rework_completion_564(bigint,text,bigint,bigint)'), 'EXECUTE'), false)
            """)
    boolean batchCaptureAvailable();

    /**
     * 在原完工事务内固定真实末序报工及原入库凭证。
     * @return 完整留存为 1，不适用或缺少足以核定的原件为 0。
     */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select(value = """
            SELECT mom_mes.capture_batch_rework_completion_564(#{tenant}, #{factory}, #{taskId}, #{outboxId})
            """, affectData = true)
    Integer captureBatchCompletion(
            @Param("tenant") Long tenant,
            @Param("factory") String factory,
            @Param("taskId") Long taskId,
            @Param("outboxId") Long outboxId);

    @Select(
            "SELECT id,tenant_id,factory_code,task_id,request_id,CASE WHEN"
                    + " OCTET_LENGTH(payload)<=65536 THEN payload ELSE NULL END AS"
                    + " payload,payload_fingerprint,created_by,created_at FROM"
                    + " mom_mes.mes_rework_completion_outbox WHERE tenant_id=#{tenant} AND"
                    + " factory_code=#{factory} AND task_id=#{taskId} ORDER BY id LIMIT 2")
    @Results(
            id = "completionOriginal",
            value = {
                @Result(column = "id", property = "id"),
                @Result(column = "tenant_id", property = "tenantId"),
                @Result(column = "factory_code", property = "factoryCode"),
                @Result(column = "task_id", property = "taskId"),
                @Result(column = "request_id", property = "requestId"),
                @Result(column = "payload", property = "payload"),
                @Result(column = "payload_fingerprint", property = "payloadFingerprint"),
                @Result(column = "created_by", property = "createdBy"),
                @Result(column = "created_at", property = "createdAt")
            })
    List<MesReworkCompletionOutboxEntity> original(
            @Param("tenant") Long tenant,
            @Param("factory") String factory,
            @Param("taskId") Long taskId);
}
