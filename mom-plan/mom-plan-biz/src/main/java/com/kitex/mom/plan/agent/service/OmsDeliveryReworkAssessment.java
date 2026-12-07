package com.kitex.mom.plan.agent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.oms.agent.dto.OmsDeliveryPromiseDTO.ReworkPlan;
import com.kitex.mom.oms.agent.dto.OmsDeliveryPromiseDTO.ReworkReview;
import com.kitex.mom.oms.entity.OmsOrderDetailsEntity;
import com.kitex.mom.oms.vo.OmsLifeVO;
import com.kitex.mom.plan.entity.PlnProductDemandEntity;
import com.kitex.mom.plan.mapper.PlnProductDemandMapper;
import com.kitex.mom.plan.vo.OmsLifePlanVO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/** 交付调查只引用该交付行正式成品计划的返工回账，不叠加子件或把整张合批工单算给本订单。 */
@Service
@RequiredArgsConstructor
public class OmsDeliveryReworkAssessment {
    private static final int LIMIT = 8;
    private final PlnProductDemandMapper demands;

    /** 保留历史缺项。数量和来源可复核后才计算剩余返工、待复检以及相对承诺日的计划偏差。 */
    public ReworkReview assess(OmsOrderDetailsEntity detail, OmsLifeVO life) {
        var all = Objects.requireNonNullElse(life.getPlanList(), List.<OmsLifePlanVO>of()).stream()
                .filter(p -> "生产计划".equals(p.getType()) && Objects.equals(detail.getProductCode(), p.getProductCode()))
                .toList();
        var affected = all.stream().filter(p -> amounts(p).anyMatch(v -> v == null || v.signum() != 0))
                .sorted(Comparator.comparing(OmsDeliveryReworkAssessment::requiresReview).reversed()
                        .thenComparing(OmsLifePlanVO::getId, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
        if (affected.isEmpty()) {
            return null;
        }
        var summary = life.getFulfillmentSummary();
        var demandNo = summary.getDemandNo();
        var scope = new HashSet<String>();
        if (!"AVAILABLE".equals(summary.getPlanDataStatus()) || !StringUtils.hasText(demandNo)
                || !sameDemand(detail, demandNo)
                || all.stream().anyMatch(p -> p.getId() == null || !StringUtils.hasText(p.getNo()) || !scope.add(p.getNo())
                        || !Objects.equals(detail.getFactoryCode(), p.getFactoryCode()) || !demandNo.equals(p.getSourceDemandNo()))) {
            return new ReworkReview("SOURCE_GAP", true, affected.size(), List.of());
        }
        var plans = new ArrayList<ReworkPlan>();
        boolean partial = affected.size() > LIMIT;
        // 展示优先保留待处理计划。是否需要重核按全部计划计算，不由明细上限决定。
        boolean needsReview = affected.stream().anyMatch(OmsDeliveryReworkAssessment::requiresReview);
        for (var plan : affected.stream().limit(LIMIT).toList()) {
            var sent = plan.getReworkNum();
            var completed = plan.getReworkCompletedNum();
            var released = plan.getReworkQualifiedNum();
            var rejected = plan.getReworkRejectedNum();
            boolean valid = validAmounts(plan);
            partial |= !valid;
            var end = plan.getScheduledEndDate();
            Long days = end == null || detail.getDeliverTime() == null ? null : ChronoUnit.DAYS.between(detail.getDeliverTime(), end);
            plans.add(new ReworkPlan(plan.getId().toString(), plan.getNo(), end, days,
                    valid ? text(sent) : null, valid ? text(completed) : null, valid ? text(released) : null,
                    valid ? text(rejected) : null, valid ? text(sent.subtract(completed)) : null,
                    valid ? text(completed.subtract(released).subtract(rejected)) : null));
        }
        return new ReworkReview(partial ? "PARTIAL" : "VERIFIED", needsReview, affected.size(), List.copyOf(plans));
    }

    /** 交付行的单位、数量和日期共同确定计划口径；同号或关联多个需求都需重核。 */
    boolean sameDemand(OmsOrderDetailsEntity detail, String demandNo) {
        var candidates = demands.selectList(new LambdaQueryWrapper<PlnProductDemandEntity>()
                .eq(PlnProductDemandEntity::getTenantId, TenantContextHolder.getTenantId())
                .eq(PlnProductDemandEntity::getFactoryCode, detail.getFactoryCode())
                .and(w -> w.eq(PlnProductDemandEntity::getDemandNo, demandNo)
                        .or().eq(PlnProductDemandEntity::getSaleOrderCodeDetails, detail.getId()))
                .last("LIMIT 2"));
        if (candidates.size() != 1) {
            return false;
        }
        var source = candidates.get(0);
        return demandNo.equals(source.getDemandNo()) && Objects.equals(detail.getId(), source.getSaleOrderCodeDetails())
                && Objects.equals(detail.getOrderCode(), source.getSaleOrderCode())
                && Objects.equals(detail.getProductCode(), source.getProductCode())
                && StringUtils.hasText(detail.getProductUnit()) && detail.getProductUnit().equals(source.getProductUnit())
                && source.getNeedNum() != null && detail.getDeliverNum() != null
                && source.getNeedNum().compareTo(detail.getDeliverNum()) == 0
                && Objects.equals(source.getPlanEndDate(), detail.getDeliverTime());
    }

    private static boolean validAmounts(OmsLifePlanVO plan) {
        return amounts(plan).allMatch(n -> n != null && n.signum() >= 0)
                && plan.getReworkNum().compareTo(plan.getReworkCompletedNum()) >= 0
                && plan.getReworkCompletedNum().compareTo(plan.getReworkQualifiedNum().add(plan.getReworkRejectedNum())) >= 0;
    }

    private static boolean requiresReview(OmsLifePlanVO plan) {
        return !validAmounts(plan) || plan.getReworkNum().compareTo(plan.getReworkQualifiedNum()) != 0;
    }

    private static Stream<BigDecimal> amounts(OmsLifePlanVO p) {
        return Stream.of(p.getReworkNum(), p.getReworkCompletedNum(), p.getReworkQualifiedNum(), p.getReworkRejectedNum());
    }

    private static String text(BigDecimal amount) {
        return amount.stripTrailingZeros().toPlainString();
    }
}
