package com.kitex.mom.wms.service.inBill.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.wms.entity.WmsInNoticeDetailEntity;
import com.kitex.mom.wms.entity.WmsInBillEntity;
import com.kitex.mom.wms.entity.WmsInNoticeEntity;
import com.kitex.mom.wms.enums.InBillTypeEnum;
import com.kitex.mom.wms.service.impl.WmsMesMaterialReturnReceiptOutboxService;
import com.kitex.mom.wms.service.inBill.AbstractWmsInBillHandler;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;

/**
 * 生产退料入库：完成库存记账后，在同一事务冻结MES实收回写事件。
 */
@Component
@RequiredArgsConstructor
public class WmsProductionReturnInBillService extends AbstractWmsInBillHandler {
    private final WmsMesMaterialReturnReceiptOutboxService outboxService;

    @Override
    public Boolean support(String billType) {
        return InBillTypeEnum.RETURN.getCode().equals(billType);
    }

    /** 原签收单件必须由仓管实扫，先核码再调用通用的自动赋码和入库流程。 */
    @Override
    public void beforeSaveDeep(WmsInBillEntity bill) {
        if (bill != null && bill.getNoticeId() != null) {
            var sources = wmsInNoticeDetailMapper.selectList(new LambdaQueryWrapper<WmsInNoticeDetailEntity>()
                    .eq(WmsInNoticeDetailEntity::getTenantId, TenantContextHolder.getTenantId())
                    .eq(WmsInNoticeDetailEntity::getFactoryCode, FactoryContextHolder.getFactoryCode())
                    .eq(WmsInNoticeDetailEntity::getNoticeId, bill.getNoticeId())
                    .isNotNull(WmsInNoticeDetailEntity::getReturnPieceBarcode));
            if (!sources.isEmpty()) {
                if (sources.size() != 1 || bill.getDetails() == null || bill.getDetails().size() != 1) {
                    throw new CheckedException("原码退库须按原通知明细逐件收货");
                }
                var source = sources.get(0);
                var line = bill.getDetails().get(0);
                if (line == null || !Objects.equals(source.getId(), line.getNoticeDetailId())
                        || !source.getReturnPieceBarcode().equals(line.getMatBarcode())
                        || !Objects.equals(source.getMatBatch(), line.getMatBatch())
                        || !Objects.equals(source.getMatCode(), line.getMatCode())
                        || !Objects.equals(source.getMatUnit(), line.getMatUnit()) || !Double.valueOf(1).equals(line.getMatNum())) {
                    throw new CheckedException("实收条码、物料、批次、单位和数量须与原单件退库通知一致");
                }
            }
        }
        super.beforeSaveDeep(bill);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void handleDocumentBizWhenAdd(WmsInBillEntity bill) {
        if (bill != null && ("2".equals(bill.getState()) || "12".equals(bill.getState()))) {
            WmsInNoticeEntity notice = bill.getNoticeId() == null ? null
                    : wmsInNoticeMapper.selectById(bill.getNoticeId());
            if (notice != null && (notice.getReturnReceiptStatus() == null
                    || "WAITING".equals(notice.getReturnReceiptStatus())
                    || "RECEIVING".equals(notice.getReturnReceiptStatus()))) {
                notice.setReturnReceiptStatus("2".equals(notice.getState()) ? "RECEIVED" : "RECEIVING");
                if (wmsInNoticeMapper.updateById(notice) != 1) {
                    throw new CheckedException("生产退料通知实收状态保存失败，整笔入库回滚");
                }
            }
            outboxService.enqueueBill(bill);
        }
    }
}
