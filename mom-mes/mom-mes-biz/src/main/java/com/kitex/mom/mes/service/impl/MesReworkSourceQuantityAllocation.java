package com.kitex.mom.mes.service.impl;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.entity.MesApsBatchAllocationEntity;
import com.kitex.mom.mes.entity.MesApsSourceQuantityEventEntity;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 计算一张返工单在原计划上的新增数量；完工继承创建凭证，复检继承完工凭证。 */
final class MesReworkSourceQuantityAllocation {
    private MesReworkSourceQuantityAllocation() {}

    /**
     * 新建一张按比例归集的返工单。按累计应占额计算增量，截住八位小数多行进位的尾差；
     * 单张新凭证只允许增加数量，舍入不能从旧返工单所在计划扣走已经确认的份额。
     */
    static List<BigDecimal> proportionalCreation(List<MesApsBatchAllocationEntity> sources,
            BigDecimal allocatedTotal, BigDecimal afterTotal, BigDecimal quantity) {
        if (allocatedTotal.signum() <= 0 || quantity.signum() <= 0) {
            throw new CheckedException("返工创建数量和来源分配合计必须为正");
        }
        List<BigDecimal> increments = new ArrayList<>(sources.size());
        BigDecimal remaining = quantity;
        for (int i = 0; i < sources.size(); i++) {
            var source = sources.get(i);
            if (source.getAllocatedQuantity() == null || source.getAllocatedQuantity().signum() <= 0) {
                throw new CheckedException("返工来源计划缺少正数分配量：" + source.getIssueNo());
            }
            BigDecimal share = remaining;
            if (i < sources.size() - 1) {
                BigDecimal target = afterTotal.multiply(source.getAllocatedQuantity())
                        .divide(allocatedTotal, 8, RoundingMode.HALF_UP);
                share = target.subtract(zero(source.getReworkQuantity())).max(BigDecimal.ZERO).min(remaining);
            }
            increments.add(share);
            remaining = remaining.subtract(share);
        }
        return increments;
    }

    /**
     * 从同一张返工单逐来源扣减，两类复检结果共用完工额度。历史整件单若已经记过小数，
     * 后续处置延续原凭证精度；不会为凑整而把已完成的数量转移到另一张计划。
     */
    static List<BigDecimal> fromOriginal(List<MesApsBatchAllocationEntity> sources,
            List<MesApsSourceQuantityEventEntity> original, List<MesApsSourceQuantityEventEntity> decisions,
            BigDecimal quantity, BigDecimal originalTotal, String reference, boolean whole, boolean completing) {
        Map<Long, String> plans = new HashMap<>();
        for (var source : sources) {
            if (source.getIssueId() == null || source.getIssueNo() == null
                    || plans.put(source.getIssueId(), source.getIssueNo()) != null) {
                throw new CheckedException("返工来源计划标识缺失或重复，请核对原批次");
            }
        }
        Map<Long, BigDecimal> available = new HashMap<>();
        BigDecimal total = BigDecimal.ZERO;
        for (var fact : original) {
            BigDecimal amount = sourceAmount(fact, plans);
            if (!Objects.equals(fact.getSourceReference(), reference)
                    || available.put(fact.getSourceIssueId(), amount) != null) {
                throw new CheckedException("返工原分录的凭证或来源计划不唯一");
            }
            total = total.add(amount);
        }
        if (originalTotal == null || original.isEmpty() || originalTotal.compareTo(total) != 0) {
            throw new CheckedException("返工单数量与原计划分录不符，请核对原创建或完工回执：" + reference);
        }
        for (var decision : decisions) {
            available.merge(decision.getSourceIssueId(), sourceAmount(decision, plans).negate(), BigDecimal::add);
        }

        List<BigDecimal> capacities = new ArrayList<>(sources.size());
        for (var source : sources) {
            BigDecimal balance = available.getOrDefault(source.getIssueId(), BigDecimal.ZERO);
            BigDecimal completed = zero(source.getReworkCompletedQuantity());
            BigDecimal ledger = completing ? zero(source.getReworkQuantity()).subtract(completed)
                    : completed.subtract(zero(source.getReworkQualifiedQuantity()))
                            .subtract(zero(source.getReworkRejectedQuantity()));
            if (balance.signum() < 0 || ledger.signum() < 0) {
                throw new CheckedException("返工计划已处置数量超过原凭证：" + source.getIssueNo());
            }
            // 旧单可能曾按批次汇总记账。两道余额都要满足，不能占用其他返工单的份额。
            BigDecimal capacity = balance.min(ledger);
            whole = whole && capacity.stripTrailingZeros().scale() <= 0;
            capacities.add(capacity);
        }
        return distribute(capacities, capacities, quantity, whole);
    }

    private static BigDecimal sourceAmount(MesApsSourceQuantityEventEntity fact, Map<Long, String> plans) {
        if (!plans.containsKey(fact.getSourceIssueId())
                || !Objects.equals(plans.get(fact.getSourceIssueId()), fact.getSourceIssueNo())
                || fact.getQuantityDelta() == null || fact.getQuantityDelta().signum() <= 0) {
            throw new CheckedException("返工分录缺少原计划或正数份额，请核对原回执");
        }
        return fact.getQuantityDelta();
    }

    private static BigDecimal zero(BigDecimal quantity) {
        return Objects.requireNonNullElse(quantity, BigDecimal.ZERO);
    }

    /** 仅用于没有逐单创建分录的历史工单，沿用原比例与逐计划可完工额度。 */
    static List<BigDecimal> increments(
            List<MesApsBatchAllocationEntity> sources, BigDecimal quantity) {
        if (quantity == null || quantity.signum() <= 0) {
            throw new CheckedException("返工完工来源分摊量必须为正");
        }
        List<BigDecimal> capacities = new ArrayList<>();
        List<BigDecimal> weights = new ArrayList<>();
        for (var source : sources) {
            BigDecimal created =
                    Objects.requireNonNullElse(source.getReworkQuantity(), BigDecimal.ZERO);
            BigDecimal completed =
                    Objects.requireNonNullElse(
                            source.getReworkCompletedQuantity(), BigDecimal.ZERO);
            BigDecimal weight = source.getAllocatedQuantity();
            if (weight == null
                    || weight.signum() <= 0
                    || completed.signum() < 0
                    || created.compareTo(completed) < 0) {
                throw new CheckedException("返工来源已有数量或分配量无效，请先核对来源账");
            }
            BigDecimal capacity = created.subtract(completed);
            capacities.add(capacity);
            weights.add(weight);
        }
        return distribute(capacities, weights, quantity, false);
    }

    /** 以八位小数或整件顺序分配本笔增量。先按权重归属，再把舍入余数补到仍有额度的行。 */
    private static List<BigDecimal> distribute(List<BigDecimal> capacities, List<BigDecimal> weights,
            BigDecimal quantity, boolean whole) {
        List<BigDecimal> increments = new ArrayList<>(capacities.size());
        BigDecimal available = BigDecimal.ZERO;
        BigDecimal remainingWeight = BigDecimal.ZERO;
        for (int i = 0; i < capacities.size(); i++) {
            increments.add(BigDecimal.ZERO);
            available = available.add(capacities.get(i));
            if (capacities.get(i).signum() > 0) {
                remainingWeight = remainingWeight.add(weights.get(i));
            }
        }
        if (available.compareTo(quantity) < 0) {
            throw new CheckedException("返工本次数量超过原计划剩余额度");
        }

        BigDecimal remaining = quantity;
        for (int i = 0; i < capacities.size() && remaining.signum() > 0; i++) {
            BigDecimal capacity = capacities.get(i);
            if (capacity.signum() == 0) {
                continue;
            }
            BigDecimal weight = weights.get(i);
            BigDecimal share = whole ? remaining.min(capacity)
                    : remaining.multiply(weight).divide(remainingWeight, 8, RoundingMode.HALF_UP)
                            .min(capacity).min(remaining);
            increments.set(i, share);
            remaining = remaining.subtract(share);
            remainingWeight = remainingWeight.subtract(weight);
        }
        // 后部来源触及额度时，按同一稳定顺序把余量补入仍有额度的来源。
        for (int i = 0; i < capacities.size() && remaining.signum() > 0; i++) {
            BigDecimal extra = capacities.get(i).subtract(increments.get(i)).min(remaining);
            increments.set(i, increments.get(i).add(extra));
            remaining = remaining.subtract(extra);
        }
        if (remaining.signum() != 0) {
            throw new CheckedException("返工来源分摊不守恒，已整体回滚");
        }
        return increments;
    }
}
