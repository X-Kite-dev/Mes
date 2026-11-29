package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.kitex.common.data.datascope.MomBaseMapper;
import com.kitex.mom.mes.dto.MesWarehouseFeedDTO;
import com.kitex.mom.mes.entity.MesWarehouseInoutEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 线边库存的入库、扣减及生产退料原流水查询。 */
@Mapper
public interface MesWarehouseInoutMapper extends MomBaseMapper<MesWarehouseInoutEntity> {

    /** 按组织、原申请主键和单号读取已写账的退料出库行，保留库存行已耗尽后的凭证。 */
    @Select("""
            SELECT id, bill_id AS request_id, source_stock_id, material_receipt_id,
                   mat_code, mat_batch, mat_barcode, mat_unit,
                   CAST(operate_num AS varchar) AS operate_num,
                   CAST(stock_before_num AS varchar) AS stock_before_num,
                   CAST(stock_after_num AS varchar) AS stock_after_num
            FROM mom_mes.mes_warehouse_inout
            WHERE tenant_id = #{tenant} AND factory_code = #{factory}
              AND bill_id = #{requestId} AND bill_no = #{requestNo}
              AND operate_type = #{direction} AND biz_type = #{business} AND del_flag = '0'
            ORDER BY id
            """)
    IPage<MesWarehouseFeedDTO.OutboundLine> pageReturnOutbounds(Page<MesWarehouseFeedDTO.OutboundLine> page,
            @Param("tenant") Long tenant, @Param("factory") String factory,
            @Param("requestId") Long requestId, @Param("requestNo") String requestNo,
            @Param("direction") String direction, @Param("business") String business);
}
