package com.kitex.mom.mdm.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mdm.dto.MdmReworkToolingUsageDTO.Command;
import com.kitex.mom.mdm.dto.MdmReworkToolingUsageDTO.FixedQuery;
import com.kitex.mom.mdm.dto.MdmReworkToolingUsageDTO.FixedReceipt;
import com.kitex.mom.mdm.dto.MdmReworkToolingUsageDTO.Line;
import com.kitex.mom.mdm.dto.MdmReworkToolingUsageDTO.Receipt;
import com.kitex.mom.mdm.dto.MdmToolingUsageLineDTO;
import com.kitex.mom.mdm.dto.MdmToolingUsageRequestDTO;
import com.kitex.mom.mdm.entity.MdmToolingUsageLedgerEntity;
import com.kitex.mom.mdm.mapper.MdmReworkToolingAuthorityMapper;
import com.kitex.mom.mdm.mapper.MdmReworkToolingAuthorityMapper.AuthorityLine;
import com.kitex.mom.mdm.mapper.MdmToolingUsageLedgerMapper;
import com.kitex.mom.mdm.service.MdmToolingService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Map;

/** 固定用量核回原实际承担派工，变动用量按真实返工轮次分别记账。 */
@Service
@RequiredArgsConstructor
public class MdmReworkToolingSettlementService {

    /** 仅允许真实返工轮次通过专用结算入口写入的业务原号前缀。 */
    public static final String REQUEST_PREFIX = "MES_REWORK_FINISH:";

    private static final String BUSINESS_TYPE = "MES_REWORK_ATTEMPT_FINISH";
    private static final String FIXED = "FIXED";
    private static final String VARIABLE = "VARIABLE";

    private final MdmReworkToolingAuthorityMapper authority;
    private final MdmToolingUsageLedgerMapper ledger;
    private final MdmToolingService toolingService;

    /**
     * 给返工领用返回已结算的原工序固定寿命，历史为空时不免除原有余寿判断。
     * @param request 实际派工及当前正数轮次
     * @return 经过原流水核对的固定工具，单件或原用量不一致时拒绝
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public FixedReceipt readFixed(FixedQuery request) {
        Scope scope = scope();
        require(request != null && request.completionVersion() > 0, "请指定当前有效的返工领用轮次");
        long arrange = parseId(request.arrangeId());
        var facts = authority.facts(scope.tenant(), scope.factory(), arrange, request.completionVersion(), null);
        verifyFacts(facts);
        var lines = new ArrayList<Line>();
        for (AuthorityLine fact : facts) {
            require(FIXED.equals(fact.chargingMode()), "固定工装预检取得了其他计量类型");
            lines.add(fixedReceipt(scope, fact));
        }
        return new FixedReceipt(request.arrangeId(), request.completionVersion(), List.copyOf(lines));
    }

    /**
     * 先核对 MES 已提交的实物报工与工装事实。已有固定工装只读取永久原账，正数变动量用本轮永久原号结算。
     * @param request 派工、当前轮次及实际已提交的逐件报工
     * @return 每件工装的原账或本轮新账，包含永久流水主键
     */
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public Receipt settle(Command request) {
        Scope scope = scope();
        require(request != null && request.completionVersion() > 0, "请指定当前有效的返工完工轮次");
        long arrange = parseId(request.arrangeId());
        long report = parseId(request.reportId());
        var facts = authority.facts(scope.tenant(), scope.factory(), arrange, request.completionVersion(), report);
        require(!facts.isEmpty(), "未取得本轮实际逐件报工、工装领用或用量依据");
        verifyFacts(facts);

        AuthorityLine first = facts.get(0);
        String requestId = REQUEST_PREFIX + arrange + ":V" + request.completionVersion();
        ledger.lockConsumption(scope.tenant(), scope.factory(), operationRequest(first.operationId()));
        var fixed = new HashMap<String, Line>();
        var expected = new HashMap<String, BigDecimal>();
        for (AuthorityLine fact : facts) {
            if (FIXED.equals(fact.chargingMode())) {
                fixed.put(fact.toolingCode(), fixedReceipt(scope, fact));
            } else if (fact.usage().signum() > 0) {
                expected.put(fact.toolingCode(), fact.usage());
            }
        }

        // 沿原库存余寿控制及同号同实物校验写入。原服务与此方法使用同一 MDM 事务。
        if (!expected.isEmpty()) {
            var debit = new MdmToolingUsageRequestDTO();
            debit.setBusinessType(BUSINESS_TYPE);
            debit.setBusinessCode(first.arrangeCode());
            debit.setRequestId(requestId);
            debit.setRemark("MES逐件返工本轮工装变动寿命结算");
            debit.setLines(expected.entrySet().stream().map(entry -> {
                var line = new MdmToolingUsageLineDTO();
                line.setToolingCode(entry.getKey());
                line.setUsage(entry.getValue());
                return line;
            }).toList());
            toolingService.consumeLife(debit);
        }
        var variable = variableReceipts(scope, requestId, first.arrangeCode(), expected);
        var lines = new ArrayList<Line>();
        for (AuthorityLine fact : facts) {
            Line booked = fixed.get(fact.toolingCode());
            if (booked == null) {
                booked = variable.get(fact.toolingCode());
            }
            if (booked == null) {
                booked = new Line(fact.toolingCode(), BigDecimal.ZERO, null, null, null, false);
            }
            lines.add(booked);
        }
        return new Receipt(request.arrangeId(), request.completionVersion(), request.reportId(), requestId,
                List.copyOf(lines));
    }

    /** 所有明细须来自同一实际工序，计量类型与原流水标记相互排斥。 */
    private void verifyFacts(List<AuthorityLine> facts) {
        if (facts.isEmpty()) {
            return;
        }
        AuthorityLine first = facts.get(0);
        require(first != null && validCode(first.arrangeCode())
                        && first.operationId() != null && first.operationId() > 0,
                "返工工装依据缺少原派工或实际工序");
        var seen = new HashSet<String>();
        for (AuthorityLine fact : facts) {
            require(fact != null && first.arrangeCode().equals(fact.arrangeCode())
                            && first.operationId().equals(fact.operationId())
                            && validCode(fact.toolingCode()) && seen.add(fact.toolingCode())
                            && validUsage(fact.usage())
                            && (FIXED.equals(fact.chargingMode()) || VARIABLE.equals(fact.chargingMode())),
                    "本轮实际派工、工装或冻结用量不一致");
            if (FIXED.equals(fact.chargingMode())) {
                require(fact.usage().signum() > 0 && validCode(fact.fixedBusinessCode())
                                && (operationRequest(fact.operationId()).equals(fact.fixedRequestId())
                                    || ("MES_FINISH:" + fact.fixedBusinessCode()).equals(fact.fixedRequestId())),
                        "固定工装缺少当前工序原扣减和承担派工");
            } else {
                require(fact.fixedRequestId() == null && fact.fixedBusinessCode() == null,
                        "变动工装不应引用固定用量的历史原账");
            }
        }
    }

    /** 在同工具上同时检查两种历史原号，通过且只允许返回其中一笔实际扣减。 */
    private Line fixedReceipt(Scope scope, AuthorityLine fact) {
        String shared = operationRequest(fact.operationId());
        String legacy = "MES_FINISH:" + fact.fixedBusinessCode();
        var originals = ledger.selectList(scopedLedger(scope)
                .eq(MdmToolingUsageLedgerEntity::getToolingCode, fact.toolingCode())
                .in(MdmToolingUsageLedgerEntity::getRequestId, List.of(shared, legacy)));
        require(originals.size() == 1, "工装[" + fact.toolingCode() + "]的固定原扣减缺失或已重复登记");
        var item = originals.get(0);
        verifyDebit(item, fact.fixedRequestId(), shared.equals(fact.fixedRequestId())
                ? "MES_OPERATION_FIXED" : "MES_TASK_FINISH", fact.fixedBusinessCode(), fact.usage());
        return new Line(item.getToolingCode(), item.getUsage(), item.getRequestId(), item.getBusinessCode(),
                item.getId().toString(), false);
    }

    /** 核回持久流水主键和用量，任何异常都随 MDM 事务回滚，MES 可用报工和版本原号重取。 */
    private Map<String, Line> variableReceipts(Scope scope, String requestId, String arrange,
            Map<String, BigDecimal> amounts) {
        var rows = ledger.selectList(scopedLedger(scope).eq(MdmToolingUsageLedgerEntity::getRequestId, requestId));
        require(rows.size() == amounts.size(), "返工轮次的工装流水与本轮权威用量不一致");
        var result = new HashMap<String, Line>();
        for (var row : rows) {
            String code = row.getToolingCode();
            verifyDebit(row, requestId, BUSINESS_TYPE, arrange, amounts.get(code));
            require(result.putIfAbsent(code, new Line(code, row.getUsage(), requestId, arrange,
                    row.getId().toString(), true)) == null, "本轮实物工装出现重复扣减流水");
        }
        return result;
    }

    private void verifyDebit(MdmToolingUsageLedgerEntity item, String request, String type, String arrange,
            BigDecimal usage) {
        require(item.getId() != null && item.getId() > 0
                        && Objects.equals(request, item.getRequestId())
                        && Objects.equals(type, item.getBusinessType())
                        && Objects.equals(arrange, item.getBusinessCode())
                        && usage != null && item.getUsage() != null && usage.compareTo(item.getUsage()) == 0
                        && item.getBeforeUsedLife() != null && item.getBeforeUsedLife().signum() >= 0
                        && item.getAfterUsedLife() != null
                        && item.getBeforeUsedLife().add(usage).compareTo(item.getAfterUsedLife()) == 0,
                "工装[" + item.getToolingCode() + "]扣减流水的原号、承担派工或寿命用量不一致");
    }

    private LambdaQueryWrapper<MdmToolingUsageLedgerEntity> scopedLedger(Scope scope) {
        return new LambdaQueryWrapper<MdmToolingUsageLedgerEntity>()
                .eq(MdmToolingUsageLedgerEntity::getTenantId, scope.tenant())
                .eq(MdmToolingUsageLedgerEntity::getFactoryCode, scope.factory());
    }

    private static Scope scope() {
        Long tenant = TenantContextHolder.getTenantId();
        String factory = FactoryContextHolder.getFactoryCode();
        require(tenant != null && tenant > 0 && !TenantContextHolder.getTenantSkip()
                        && validCode(factory) && !Boolean.TRUE.equals(FactoryContextHolder.getFactorySkip()),
                "返工工装结算缺少实际租户或工厂");
        return new Scope(tenant, factory);
    }

    private static long parseId(String value) {
        require(value != null && value.matches("[1-9][0-9]{0,18}"), "返工结算的派工或报工编号无效");
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException invalid) {
            throw new CheckedException("返工结算的派工或报工编号无效");
        }
    }

    private static String operationRequest(Long operationId) {
        return "MES_OP_FIXED:" + operationId;
    }

    private static boolean validCode(String code) {
        return code != null && !code.isBlank() && code.length() <= 100 && code.equals(code.strip())
                && code.codePoints().noneMatch(Character::isISOControl);
    }

    private static boolean validUsage(BigDecimal usage) {
        if (usage == null || usage.signum() < 0) {
            return false;
        }
        BigDecimal exact = usage.stripTrailingZeros();
        return exact.scale() <= 6 && exact.precision() - exact.scale() <= 14;
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new CheckedException(message);
        }
    }

    private record Scope(long tenant, String factory) {
    }
}
