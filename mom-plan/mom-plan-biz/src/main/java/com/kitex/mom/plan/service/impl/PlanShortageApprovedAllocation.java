package com.kitex.mom.plan.service.impl;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.kitex.mom.plan.dto.PlanMatSubstituteAllocationDTO;
import com.kitex.mom.plan.dto.PlanMrpShortageLineDTO;
import com.kitex.mom.plan.entity.PlanMatMrpEntity;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/** 从 MRP 实际决策提取原预留的批准分配；撤销保留的历史快照不能作为有效替代。 */
final class PlanShortageApprovedAllocation {
    private PlanShortageApprovedAllocation() {
    }

    /** 同一批准行须能核清替代料、单位、当量、比例和实物量，旧快照有缺项则整行待核。 */
    static void attach(PlanMatMrpEntity row, PlanMrpShortageLineDTO line) {
        line.setRemainingDemandKnown(row.getRemainingDemandNum() != null && row.getRemainingDemandNum().signum() >= 0);
        if (!"APPROVED".equals(row.getSubstituteStatus()) && !"PARTIAL_APPROVED".equals(row.getSubstituteStatus())) {
            return;
        }
        line.setApprovedAllocationVerified(false);
        if (StrUtil.hasBlank(row.getMaterialReservationNo(), row.getMatUnit(), row.getSubstituteAllocation())) {
            return;
        }
        List<PlanMatSubstituteAllocationDTO> allocations;
        try {
            allocations = JSONUtil.toList(row.getSubstituteAllocation(), PlanMatSubstituteAllocationDTO.class);
        } catch (RuntimeException invalidSnapshot) {
            return;
        }
        if (allocations == null || allocations.isEmpty()) {
            return;
        }
        var codes = new HashSet<String>();
        var parts = new ArrayList<PlanMrpShortageLineDTO.ApprovedAllocation>();
        for (var item : allocations) {
            if (item == null || StrUtil.hasBlank(item.getSubstituteCode(), item.getSubstituteUnit())
                    || !codes.add(item.getSubstituteCode()) || !positive(item.getSubstituteRatio())
                    || !positive(item.getActualNum()) || !positive(item.getRequirementNum())
                    || item.getRequirementNum().multiply(item.getSubstituteRatio()).compareTo(item.getActualNum()) != 0) {
                return;
            }
            parts.add(new PlanMrpShortageLineDTO.ApprovedAllocation(item.getSubstituteCode(), item.getSubstituteUnit(),
                    item.getSubstituteRatio().toPlainString(), item.getRequirementNum().toPlainString(), item.getActualNum().toPlainString()));
        }
        line.setApprovedAllocations(parts);
        line.setApprovedAllocationVerified(true);
    }

    /** 数量与批准使用 PLAN 冻结决策，预留完整性取本次 WMS 账本读取；不可读取时留待核。 */
    static String evidenceGap(PlanMatMrpEntity row, PlanMrpShortageLineDTO line) {
        if (!Boolean.TRUE.equals(line.getRemainingDemandKnown())) {
            return "原 MRP 剩余需求量待核";
        }
        if (Boolean.FALSE.equals(line.getApprovedAllocationVerified())) {
            return "替代批准分配与预留待核";
        }
        if (StrUtil.isNotBlank(row.getMaterialReservationNo()) && !Boolean.TRUE.equals(row.getMaterialReservationHealthy())) {
            return "替代料预留待核";
        }
        if (StrUtil.isNotBlank(row.getMainMaterialReservationNo()) && !Boolean.TRUE.equals(row.getMainMaterialReservationHealthy())) {
            return "主料预留待核";
        }
        return null;
    }

    private static boolean positive(BigDecimal value) {
        return value != null && value.signum() > 0;
    }
}
