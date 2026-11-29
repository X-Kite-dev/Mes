package com.kitex.mom.wms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.common.data.datascope.MomBaseMapper;
import com.kitex.mom.wms.entity.WmsQmsFinishedGoodsDecisionReversalOutboxEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 访问WMS到QMS的质量逆向执行结果可靠投递事件。
 */
@Mapper
public interface WmsQmsFinishedGoodsDecisionReversalOutboxMapper
        extends MomBaseMapper<WmsQmsFinishedGoodsDecisionReversalOutboxEntity> {
    /**
     * 以 WMS 登记重试和租约时使用的本地时间筛选到期事件。这里只读取候选标识，投递时再按原租户和工厂加锁。
     *
     * @param dueAt 本次扫描的 WMS 时间，与无时区的重试、租约字段使用同一时钟
     * @param limit 本轮最多处理的事件数
     * @return 到期的待发、重试或租约已过期的事件
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("""
            SELECT id, tenant_id, factory_code, correction_id
            FROM wms_qms_finished_goods_decision_reversal_outbox
            WHERE del_flag = '0'
              AND ((status IN ('PENDING', 'RETRY') AND next_attempt_time <= #{dueAt})
                OR (status = 'SENDING' AND lease_until <= #{dueAt}))
            ORDER BY COALESCE(next_attempt_time, lease_until), id
            LIMIT #{limit}
            """)
    List<WmsQmsFinishedGoodsDecisionReversalOutboxEntity> dueAcrossTenants(
            @Param("dueAt") LocalDateTime dueAt, @Param("limit") int limit);
}
