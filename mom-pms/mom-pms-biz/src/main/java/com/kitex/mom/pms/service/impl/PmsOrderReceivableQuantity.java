package com.kitex.mom.pms.service.impl;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.pms.entity.PmsOrderDetailEntity;
import com.kitex.mom.pms.entity.PmsOrderEntity;
import com.kitex.mom.pms.mapper.PmsOrderDetailMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 按精确采购原行核算可建收料单数量，供预览及原单锁内的正式提交共同使用。 */
@Component
@RequiredArgsConstructor
class PmsOrderReceivableQuantity {

    private final PmsOrderDetailMapper orderLines;

    /** 可收量按订购量扣除已到货、已撤回及其他未结收料单尚未过账的占用。 */
    Map<Long, BigDecimal> available(PmsOrderEntity order, List<PmsOrderDetailEntity> lines, Long exceptBill) {
        Map<Long, BigDecimal> result = new HashMap<>();
        Map<Long, PmsOrderDetailEntity> sources = new HashMap<>();
        for (var line : lines) {
            if (!Objects.equals(line.getPmsOrderId(), order.getId()) || !Objects.equals(line.getTenantId(), order.getTenantId())
                    || !Objects.equals(line.getFactoryCode(), order.getFactoryCode())) {
                throw new CheckedException("采购订单行不属于当前工厂原单");
            }
            sources.put(line.getId(), line);
            result.put(line.getId(), outstanding(line));
        }
        for (var receipt : orderLines.openReceiptLines(order.getTenantId(), order.getFactoryCode(), order.getPmsOrderNo(), exceptBill)) {
            if (receipt.getOrderDetailId() == null) {
                throw new CheckedException("未结收料明细 " + receipt.getId() + " 缺少原订单行，无法核算占用");
            }
            var original = sources.get(receipt.getOrderDetailId());
            if (original == null) {
                continue;
            }
            requireMaterial(original, receipt.getMatCode(), receipt.getMatUnit());
            BigDecimal planned = quantity(receipt.getShouldNum(), "原应收量");
            BigDecimal posted = quantity(receipt.getInNum(), "原收料行累计入库量");
            BigDecimal reserved = planned.subtract(posted);
            BigDecimal available = result.get(original.getId()).subtract(reserved);
            if (reserved.signum() < 0 || available.signum() < 0) {
                throw new CheckedException("采购订单行 " + original.getId() + " 与收料明细占用量不一致");
            }
            result.put(original.getId(), available);
        }
        return result;
    }

    /** 尚未到货的有效订单量；采购旧行的空累计数沿既有口径表示尚未到货或撤回。 */
    static BigDecimal outstanding(PmsOrderDetailEntity line) {
        BigDecimal ordered = quantity(line.getOrderNum(), "订购量");
        BigDecimal arrived = quantity(Objects.requireNonNullElse(line.getArrivalNum(), 0D), "累计到货量");
        BigDecimal cancelled = quantity(Objects.requireNonNullElse(line.getCancelledNum(), 0D), "已撤回量");
        BigDecimal balance = ordered.subtract(arrived).subtract(cancelled);
        if (ordered.signum() <= 0 || balance.signum() < 0) {
            throw new CheckedException("采购订单行 " + line.getId() + " 的订购、到货与撤回数量不一致");
        }
        return balance;
    }

    /** 下游单据与原订单行使用同一物料和基本单位，历史缺单位时要求回核。 */
    static void requireMaterial(PmsOrderDetailEntity original, String code, String unit) {
        if (code == null || code.isBlank() || !code.equals(original.getMatCode())
                || unit == null || unit.isBlank() || !unit.equals(original.getMatUnit())) {
            throw new CheckedException("物料或单位与采购订单行 " + original.getId() + " 不一致，请核对原单");
        }
    }

    private static BigDecimal quantity(Double value, String field) {
        if (value == null || !Double.isFinite(value) || value < 0) {
            throw new CheckedException(field + "缺失或无效，无法核算可收量");
        }
        return BigDecimal.valueOf(value);
    }
}
