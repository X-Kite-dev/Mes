package com.kitex.mom.qms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.kitex.mom.qms.entity.QmsInspectionProcedureTaskEntity;
import com.kitex.mom.qms.entity.QmsInspectionProductTaskEntity;
import com.kitex.mom.qms.entity.QmsReworkOrderEntity;
import com.kitex.mom.qms.entity.QmsReworkResultOutboxEntity;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface QmsReworkResultOutboxMapper extends BaseMapper<QmsReworkResultOutboxEntity> {
    @Select("SELECT mom_qms.mom_rework_result_outbox_ready_v1()")
    Integer schemaVersion();

    @Select(
            "SELECT * FROM mom_qms.qms_rework_order WHERE id=#{id} AND tenant_id=#{tenant} AND"
                    + " factory_code=#{factory} AND del_flag='0' FOR UPDATE")
    QmsReworkOrderEntity lockOrder(
            @Param("id") Long id, @Param("tenant") Long tenant, @Param("factory") String factory);

    @Select(
            "SELECT * FROM mom_qms.qms_inspection_procedure_task WHERE id=#{id} AND"
                    + " tenant_id=#{tenant} AND factory_code=#{factory} AND del_flag='0'")
    QmsInspectionProcedureTaskEntity procedure(
            @Param("id") Long id, @Param("tenant") Long tenant, @Param("factory") String factory);

    @Select(
            "SELECT * FROM mom_qms.qms_inspection_product_task WHERE id=#{id} AND"
                    + " tenant_id=#{tenant} AND factory_code=#{factory} AND del_flag='0'")
    QmsInspectionProductTaskEntity product(
            @Param("id") Long id, @Param("tenant") Long tenant, @Param("factory") String factory);

    // 仅发现后台候选；不返回原文，投递时恢复单组织并重新加锁核验。
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select(
            "SELECT id,tenant_id,factory_code FROM mom_qms.qms_rework_result_outbox q WHERE status"
                    + " IN('PENDING','RETRY_WAIT') AND next_attempt_time<=CURRENT_TIMESTAMP AND NOT"
                    + " EXISTS(SELECT 1 FROM mom_qms.qms_rework_result_outbox p WHERE"
                    + " p.tenant_id=q.tenant_id AND p.factory_code=q.factory_code AND"
                    + " p.order_id=q.order_id AND p.sequence_no<q.sequence_no AND"
                    + " p.status<>'DELIVERED') ORDER BY next_attempt_time,id LIMIT 50")
    List<QmsReworkResultOutboxEntity> due();

    /** 新旧两种出站合同分别部署，未安装版本化队列时旧合同正常运行。 */
    @Select("SELECT to_regprocedure('mom_qms.capture_piece_rework_epoch_result_461(bigint,text,bigint,bigint)') IS NOT NULL")
    boolean epochInstalled();

    /** 在逐件检验事务中保存新版结果。普通检验没有版本化收件，返回空。 */
    @Select(value = """
            SELECT mom_qms.capture_piece_rework_epoch_result_461(#{tenant},#{factory},#{inspection},#{event})
            """, affectData = true)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Long captureEpoch(@Param("tenant") Long tenant, @Param("factory") String factory,
            @Param("inspection") Long inspection, @Param("event") Long event);

    /** 仅向后台扫描返回候选身份，不返回跨工厂业务原件。 */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("SELECT id,tenant_id,factory_code FROM mom_qms.due_piece_epoch_results_461()")
    List<QmsReworkResultOutboxEntity> dueEpoch();

    /** 在单组织事务锁定该版本最早待发结果。 */
    @Select(value = """
            SELECT mom_qms.lock_piece_epoch_result_delivery_461(#{tenant},#{factory},#{event})::text
            """, affectData = true)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    String lockEpoch(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("event") Long event);

    /** 按 MES 明确确认推进原件发送状态，未知响应按原号恢复。 */
    @Select(value = """
            SELECT mom_qms.confirm_piece_epoch_result_delivery_461(#{tenant},#{factory},#{event},#{delivered})
            """, affectData = true)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    String confirmEpoch(@Param("tenant") Long tenant, @Param("factory") String factory,
            @Param("event") Long event, @Param("delivered") boolean delivered);

    /** 人工恢复本协调单新版本的最早未确认结果，保留原请求和发送历史。 */
    @Select(value = """
            SELECT mom_qms.retry_piece_epoch_result_461(#{tenant},#{factory},#{order})
            """, affectData = true)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Long retryEpoch(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("order") Long order);
}
