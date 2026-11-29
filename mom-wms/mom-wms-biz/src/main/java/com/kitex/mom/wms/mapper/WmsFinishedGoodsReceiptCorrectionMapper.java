package com.kitex.mom.wms.mapper;

import com.kitex.common.data.datascope.MomBaseMapper;
import com.kitex.mom.wms.entity.WmsFinishedGoodsReceiptCorrectionEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 访问成品实收入库红冲申请主账。
 */
@Mapper
public interface WmsFinishedGoodsReceiptCorrectionMapper
        extends MomBaseMapper<WmsFinishedGoodsReceiptCorrectionEntity> {

    /**
     * 在当前租户锁定原工厂的已执行红冲单。人工续投、MES 与 QMS 投递均先锁主账，再锁事件。
     *
     * @param correctionId 事件所属的红冲单主键
     * @param factoryCode 事件所属工厂
     * @return 已锁定的主键，找不到对应已执行红冲单时为空
     */
    @Select("""
            SELECT id
            FROM wms_finished_goods_receipt_correction
            WHERE id = #{correctionId} AND factory_code = #{factoryCode}
              AND del_flag = '0' AND status = 'EXECUTED'
            FOR UPDATE
            """)
    Long lockExecutedForDelivery(@Param("correctionId") Long correctionId, @Param("factoryCode") String factoryCode);
}
