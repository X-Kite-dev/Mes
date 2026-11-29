package com.kitex.mom.wms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.common.data.datascope.MomBaseMapper;
import com.kitex.mom.wms.entity.WmsMesMaterialReturnReceiptOutboxEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/**
 * WMS生产退料实收事件可靠投递箱。
 */
@Mapper
public interface WmsMesMaterialReturnReceiptOutboxMapper
        extends MomBaseMapper<WmsMesMaterialReturnReceiptOutboxEntity> {
    /**
     * 以 WMS 登记重试和租约时使用的本地时间筛选到期事件。这里只读取候选标识，投递时再按原租户和工厂加锁。
     *
     * @param dueAt 本次扫描的 WMS 时间，与无时区的重试、租约字段使用同一时钟
     * @param limit 本轮最多处理的事件数
     * @return 到期的待发、重试或租约已过期的事件
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("""
            SELECT id, tenant_id, factory_code
            FROM wms_mes_material_return_receipt_outbox
            WHERE del_flag = '0'
              AND ((status IN ('PENDING', 'RETRY') AND next_attempt_time <= #{dueAt})
                OR (status = 'SENDING' AND lease_until <= #{dueAt}))
            ORDER BY COALESCE(next_attempt_time, lease_until), id
            LIMIT #{limit}
            """)
    List<WmsMesMaterialReturnReceiptOutboxEntity> dueAcrossTenants(
            @Param("dueAt") LocalDateTime dueAt, @Param("limit") int limit);

    /** 单件通知与真实 IN 流水；短收为零时保留应收原码，实收字段为空。 */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("""
            SELECT d.return_piece_barcode AS expected_barcode, p.mat_barcode AS actual_barcode, p.id AS flow_id
            FROM mom_wms.wms_in_notice_detail d
            LEFT JOIN LATERAL (
                SELECT f.id, f.mat_barcode
                FROM mom_wms.wms_in_bill b
                JOIN mom_wms.wms_in_bill_detail l ON l.bill_id = b.id AND l.notice_detail_id = d.id
                    AND l.tenant_id = b.tenant_id AND l.factory_code = b.factory_code AND l.del_flag = '0'
                JOIN mom_wms.wms_inout_flow f ON f.bill_id = b.id AND f.bill_detail_id = l.id
                    AND f.tenant_id = b.tenant_id AND f.factory_code = b.factory_code AND f.del_flag = '0'
                WHERE b.notice_id = d.notice_id AND b.tenant_id = d.tenant_id AND b.factory_code = d.factory_code
                  AND b.state IN ('2','12') AND b.del_flag = '0' AND f.operate_type = 'in' AND f.bill_type = 'return'
                  AND f.serial_managed AND f.mat_num = 1 AND f.source_stock_id IS NOT NULL
                  AND f.source_in_bill_id = b.id AND f.source_in_bill_detail_id = l.id
                  AND f.mat_code = d.mat_code AND f.mat_batch = d.mat_batch AND f.mat_unit = d.mat_unit
            ) p ON true
            WHERE d.tenant_id = #{tenant} AND d.factory_code = #{factory} AND d.notice_id = #{noticeId}
              AND d.del_flag = '0' AND d.return_piece_barcode IS NOT NULL
            """)
    List<PiecePosting> piecePostings(@Param("tenant") Long tenant, @Param("factory") String factory,
                                    @Param("noticeId") Long noticeId);

    /** 通知的应收码、流水实收码与流水主键；后两者仅在实际入账后取值。 */
    record PiecePosting(String expectedBarcode, String actualBarcode, Long flowId) {
    }
}
