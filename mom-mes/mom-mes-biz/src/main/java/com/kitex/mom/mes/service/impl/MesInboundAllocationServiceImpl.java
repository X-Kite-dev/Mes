package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.entity.MesTaskInWmsReceiptDetailEntity;
import com.kitex.mom.mes.entity.MesTaskInWmsReceiptReverseDetailEntity;
import com.kitex.mom.mes.mapper.MesTaskInWmsReceiptDetailMapper;
import com.kitex.mom.mes.mapper.MesTaskInWmsReceiptReverseDetailMapper;
import com.kitex.mom.mes.service.MesInboundAllocationService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 按原报工分配扣除实物红冲，整单未收货作废时释放该申请全部占用。
 */
@Service
@RequiredArgsConstructor
public class MesInboundAllocationServiceImpl
        extends ServiceImpl<MesTaskInWmsReceiptDetailMapper, MesTaskInWmsReceiptDetailEntity>
        implements MesInboundAllocationService {

    private final MesTaskInWmsReceiptReverseDetailMapper reverseDetailMapper;

    @Override
    public List<MesTaskInWmsReceiptDetailEntity> activeByTask(String taskCode, String factoryCode, boolean lock) {
        List<MesTaskInWmsReceiptDetailEntity> original = list(new LambdaQueryWrapper<MesTaskInWmsReceiptDetailEntity>()
                .eq(MesTaskInWmsReceiptDetailEntity::getTaskCode, taskCode)
                .eq(MesTaskInWmsReceiptDetailEntity::getFactoryCode, factoryCode)
                // 作废整笔释放，原分配行永久保留；只认同组织、同工单的原回执。
                .notExists("""
                        SELECT 1 FROM mom_mes.mes_task_in_wms_receipt r
                        WHERE r.id=mes_task_in_wms_receipt_detail.receipt_id
                          AND r.tenant_id=mes_task_in_wms_receipt_detail.tenant_id
                          AND r.factory_code=mes_task_in_wms_receipt_detail.factory_code
                          AND r.mes_task_code=mes_task_in_wms_receipt_detail.task_code
                          AND r.del_flag='0' AND r.void_notice_id IS NOT NULL
                        """)
                .orderByAsc(MesTaskInWmsReceiptDetailEntity::getId)
                .last((lock ? "LIMIT 10001 FOR UPDATE" : "LIMIT 10001")));
        if (original.size() > 10000) {
            throw new CheckedException("工单成品入库来源明细超过10000条，禁止截断净额核验");
        }
        if (original.isEmpty()) {
            return original;
        }
        List<MesTaskInWmsReceiptReverseDetailEntity> reversed = reverseDetailMapper.selectList(
                new LambdaQueryWrapper<MesTaskInWmsReceiptReverseDetailEntity>()
                        .in(MesTaskInWmsReceiptReverseDetailEntity::getReceiptDetailId,
                                original.stream().map(MesTaskInWmsReceiptDetailEntity::getId).toList())
                        .orderByAsc(MesTaskInWmsReceiptReverseDetailEntity::getId)
                        .last(lock ? "FOR UPDATE" : ""));
        Map<Long, MesTaskInWmsReceiptDetailEntity> sources = new HashMap<>();
        for (MesTaskInWmsReceiptDetailEntity item : original) {
            if (item.getAllocatedQuantity() == null || item.getAllocatedQuantity().signum() <= 0) {
                throw new CheckedException("原成品入库分配量无效，无法核对剩余占用");
            }
            sources.put(item.getId(), item);
        }
        Map<Long, BigDecimal> reversedByDetail = new HashMap<>();
        for (MesTaskInWmsReceiptReverseDetailEntity item : reversed) {
            // 外键分别存在不等于这些单据属于同一笔分配，不能把别的报工或工厂的红冲用于释放本行。
            MesTaskInWmsReceiptDetailEntity source = sources.get(item.getReceiptDetailId());
            if (source == null || !Objects.equals(source.getReportId(), item.getReportId())
                    || !Objects.equals(source.getReceiptId(), item.getReceiptId())
                    || !Objects.equals(source.getTenantId(), item.getTenantId())
                    || !Objects.equals(source.getFactoryCode(), item.getFactoryCode())) {
                throw new CheckedException("成品入库红冲明细与原报工分配归属不一致，请核对原入库申请");
            }
            if (item.getReversedQuantity() == null || item.getReversedQuantity().signum() <= 0) {
                throw new CheckedException("成品入库来源存在无效红冲数量，请先完成业务账修复");
            }
            reversedByDetail.merge(item.getReceiptDetailId(), item.getReversedQuantity(), BigDecimal::add);
        }
        // 同一 SqlSession 可以重复返回相同的行对象。净额是读模型，不可覆盖原分配数量。
        List<MesTaskInWmsReceiptDetailEntity> active = new ArrayList<>();
        for (MesTaskInWmsReceiptDetailEntity item : original) {
            BigDecimal allocated = item.getAllocatedQuantity();
            BigDecimal remaining = allocated.subtract(
                    reversedByDetail.getOrDefault(item.getId(), BigDecimal.ZERO));
            if (remaining.signum() < 0) {
                throw new CheckedException("成品入库来源累计红冲超过原分配数量，请先完成业务账修复");
            }
            if (remaining.signum() > 0) {
                MesTaskInWmsReceiptDetailEntity net = new MesTaskInWmsReceiptDetailEntity();
                BeanUtils.copyProperties(item, net);
                net.setAllocatedQuantity(remaining);
                active.add(net);
            }
        }
        return List.copyOf(active);
    }
}
