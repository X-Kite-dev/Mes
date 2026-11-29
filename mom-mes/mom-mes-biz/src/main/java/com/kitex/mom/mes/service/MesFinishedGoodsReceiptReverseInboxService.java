package com.kitex.mom.mes.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.kitex.mom.mes.dto.MesFinishedGoodsReceiptReverseEvent;
import com.kitex.mom.mes.entity.MesFinishedGoodsReceiptReverseInboxEntity;

/**
 * WMS成品实物红冲的MES永久收件箱服务。
 */
public interface MesFinishedGoodsReceiptReverseInboxService
        extends IService<MesFinishedGoodsReceiptReverseInboxEntity> {
    /**
     * 在当前租户、工厂按原入库申请串行受理红冲。同一事件重投返回原回执。
     * MES 工单、入库来源与批次分摊在本地事务登记，PLAN 按来源计划和永久请求号回写。
     */
    MesFinishedGoodsReceiptReverseEvent.Receipt receive(MesFinishedGoodsReceiptReverseEvent event);

    /** 核实拟扣减的仓库条码和数量能否释放原申请的报工；失败返回业务原因，不修改库存或入库分配。 */
    void checkSources(MesFinishedGoodsReceiptReverseEvent.SourceCheck check);

    /**
     * 在当前租户及工厂按永久事件号查询 MES 已确认原件，尚未受理时返回空。
     */
    MesFinishedGoodsReceiptReverseEvent.Receipt receipt(String eventId);
}
