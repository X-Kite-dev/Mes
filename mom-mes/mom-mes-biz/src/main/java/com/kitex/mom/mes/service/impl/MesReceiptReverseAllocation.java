package com.kitex.mom.mes.service.impl;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.dto.MesFinishedGoodsReceiptReverseEvent.StockLine;
import com.kitex.mom.mes.entity.MesTaskInWmsReceiptDetailEntity;
import com.kitex.mom.mes.enums.ReportModeEnum;
import com.kitex.mom.mes.mapper.MesTaskInWmsReceiptDetailMapper.ReportOrigin;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 将一笔仓库红冲归入同一 MES 入库申请当前仍占用的报工，输出每行应写入反向账的数量。 */
final class MesReceiptReverseAllocation {

    private MesReceiptReverseAllocation() {
    }

    /** V1 至 V3 及数量报工沿原分配顺序恢复；active 已按不可变分配主键排序。 */
    static List<Release> byQuantity(List<MesTaskInWmsReceiptDetailEntity> active, BigDecimal quantity) {
        List<Release> result = new ArrayList<>();
        BigDecimal remaining = quantity;
        for (var detail : active) {
            if (remaining.signum() == 0) {
                break;
            }
            BigDecimal use = remaining.min(detail.getAllocatedQuantity());
            result.add(new Release(detail, use));
            remaining = remaining.subtract(use);
        }
        if (remaining.signum() != 0) {
            throw new CheckedException("原申请报工净占用不足以承接本次红冲");
        }
        return result;
    }

    /**
     * 逐件码仅在原申请中唯一匹配时使用，已释放的同码仍参与身份核对。
     * 未扫码的余量涉及单件时，只能一次释放所有剩余来源，避免下一次申请选中错误实物。
     */
    static List<Release> byStock(List<ReportOrigin> originals, List<MesTaskInWmsReceiptDetailEntity> active,
                                 List<StockLine> lines, BigDecimal quantity) {
        Map<String, List<Long>> byCode = new HashMap<>();
        Set<Long> serialIds = new HashSet<>();
        Set<Long> originalIds = new HashSet<>();
        for (var origin : originals) {
            if (origin.reportId() == null || !originalIds.add(origin.detailId()) || origin.reportMode() == null) {
                throw new CheckedException("原入库分配缺少唯一报工或冻结的对象模式，请核实原派工");
            }
            ReportModeEnum mode;
            try {
                mode = ReportModeEnum.fromCode(origin.reportMode());
            } catch (IllegalArgumentException unsupported) {
                throw new CheckedException("原申请报工模式无法识别，请核实原派工", unsupported);
            }
            if (mode == ReportModeEnum.ONE_CODE || mode == ReportModeEnum.PACKAGE_ONE_CODE) {
                if (origin.identifier() == null || origin.identifier().isBlank()
                        || origin.originalQuantity() == null || BigDecimal.ONE.compareTo(origin.originalQuantity()) != 0) {
                    throw new CheckedException("原申请逐件报工缺少规范 SN 或单件分配量不等于 1");
                }
                serialIds.add(origin.detailId());
                // 同一通知里的重复 SN 不能按报工时间或明细顺序择一。
                byCode.computeIfAbsent(origin.identifier(), key -> new ArrayList<>()).add(origin.detailId());
            }
        }
        Map<Long, MesTaskInWmsReceiptDetailEntity> available = new HashMap<>();
        for (var detail : active) {
            if (!originalIds.contains(detail.getId())) {
                throw new CheckedException("报工净占用与原入库分配身份不一致");
            }
            available.put(detail.getId(), detail);
        }
        if (serialIds.isEmpty()) {
            return byQuantity(active, quantity);
        }

        List<Release> result = new ArrayList<>();
        Set<Long> matched = new HashSet<>();
        BigDecimal remaining = quantity;
        boolean otherBarcode = false;
        for (var line : lines) {
            if (line.getBarcode() == null) {
                continue;
            }
            var candidates = byCode.get(line.getBarcode());
            if (candidates == null) {
                otherBarcode = true;
                continue;
            }
            if (candidates.size() != 1) {
                throw new CheckedException("红冲条码 " + line.getBarcode() + " 对应多笔原报工，请核实原申请");
            }
            Long id = candidates.get(0);
            var detail = available.get(id);
            if (detail == null || !matched.add(id) || BigDecimal.ONE.compareTo(line.getQuantity()) != 0
                    || BigDecimal.ONE.compareTo(detail.getAllocatedQuantity()) != 0) {
                throw new CheckedException("红冲条码 " + line.getBarcode() + " 无法唯一归属原申请的一件剩余报工");
            }
            result.add(new Release(detail, BigDecimal.ONE));
            remaining = remaining.subtract(BigDecimal.ONE);
        }

        var rest = active.stream().filter(detail -> !matched.contains(detail.getId())).toList();
        boolean includesSerial = rest.stream().anyMatch(detail -> serialIds.contains(detail.getId()));
        if (otherBarcode && includesSerial) {
            throw new CheckedException("红冲库存条码未匹配原申请的逐件报工，请核对仓库实录条码和 MES 规范 SN");
        }
        if (remaining.signum() > 0 && includesSerial) {
            BigDecimal total = rest.stream().map(MesTaskInWmsReceiptDetailEntity::getAllocatedQuantity)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            if (remaining.compareTo(total) != 0) {
                throw new CheckedException("红冲库存缺少可唯一确定单件的条码，请选择带原 SN 的库存行");
            }
        }
        result.addAll(byQuantity(rest, remaining));
        return result;
    }

    /** 原分配及本次应释放的正数量，单位与正向入库相同。 */
    record Release(MesTaskInWmsReceiptDetailEntity detail, BigDecimal quantity) {
    }
}
