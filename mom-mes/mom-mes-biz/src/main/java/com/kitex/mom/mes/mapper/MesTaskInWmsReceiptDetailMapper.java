package com.kitex.mom.mes.mapper;

import com.kitex.common.data.datascope.MomBaseMapper;
import com.kitex.mom.mes.entity.MesTaskInWmsReceiptDetailEntity;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.util.List;

/**
 * 成品入库报工来源分配明细访问层。
 */
@Mapper
public interface MesTaskInWmsReceiptDetailMapper extends MomBaseMapper<MesTaskInWmsReceiptDetailEntity> {

    /** 原申请的全部报工身份，含此前已经释放的行。缺失报工也保留该行供调用方识别异常。 */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("""
            SELECT d.id AS detail_id, r.id AS report_id,
                   coalesce(nullif(r.report_mode,''),nullif(a.report_mode,''),a.route_type) AS report_mode,
                   r.transfer_code AS identifier, d.allocated_quantity AS original_quantity
              FROM mom_mes.mes_task_in_wms_receipt_detail d
              LEFT JOIN mom_mes.mes_task_report r ON r.id=d.report_id
               AND r.tenant_id=d.tenant_id AND r.factory_code=d.factory_code AND r.task_code=d.task_code
               AND r.arrange_code=d.arrange_code AND r.produce_task_code=d.produce_task_code AND r.del_flag='0'
               AND r.request_id IS NOT DISTINCT FROM d.report_request_id
              LEFT JOIN mom_mes.mes_task_arrange a ON nullif(r.report_mode,'') IS NULL AND a.tenant_id=d.tenant_id
               AND a.factory_code=d.factory_code AND a.task_code=d.task_code AND a.code=d.arrange_code
               AND a.produce_task_code=d.produce_task_code AND a.del_flag='0'
             WHERE d.tenant_id=#{tenant} AND d.factory_code=#{factory} AND d.receipt_id=#{receipt}
               AND d.task_code=#{task} AND d.del_flag='0'
             ORDER BY d.id
            """)
    List<ReportOrigin> reverseOrigins(@Param("tenant") Long tenant, @Param("factory") String factory,
                                      @Param("receipt") Long receipt, @Param("task") String task);

    /**
     * @param detailId 原不可变入库分配主键
     * @param reportId 已核实同工单、同工序、同派工及原请求的报工主键
     * @param reportMode 报工对象模式，旧单按原派工的冻结配置回读
     * @param identifier 该笔报工的规范实物码
     * @param originalQuantity 原分配总量，使用报工基本单位
     */
    record ReportOrigin(Long detailId, Long reportId, String reportMode, String identifier,
                        BigDecimal originalQuantity) {
    }
}
