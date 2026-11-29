package com.kitex.mom.plan.service.impl;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mdm.dto.MdmProductionLotPolicyCatalogDTO;
import com.kitex.mom.mdm.dto.MdmProductionLotPolicyCatalogQueryDTO;
import com.kitex.mom.mdm.entity.MdmProductionLotPolicyEntity;
import com.kitex.mom.mdm.enums.MaterialInboundAllocationMode;
import com.kitex.mom.mdm.feign.RemoteMdmProductionLotPolicyService;
import com.kitex.mom.plan.entity.PlnMpsLineEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDateTime;
import java.util.*;

/**
 * MPS生产批量策略解析与数量约束。
 *
 * <p>所有候选桶均须满足物料整件或可分割的计量口径；存在 ACTIVE 策略时，还必须
 * 同时满足最小、最大和整批倍数。MDM不可用、目录冲突或策略内容不合法时故障关闭。</p>
 */
@Service
@RequiredArgsConstructor
public class PlnMpsLotSizingService {

    private static final int SCALE = 6;
    private static final int MAX_BATCHES = 500;
    private final RemoteMdmProductionLotPolicyService policyService;

    private final PlnBatchMaterialQuantities materialQuantities;

    /** 读取当前组织的物料计量口径和有效批量版本，生成预览、提交及复核共用的证据。 */
    public Catalog load(String factoryCode, Collection<String> productCodes) {
        if (StrUtil.isBlank(factoryCode) || productCodes == null || productCodes.isEmpty()
                || productCodes.stream().anyMatch(code -> StrUtil.isBlank(code) || !code.equals(code.trim()))) {
            throw new CheckedException("生产批量策略查询缺少工厂或产品范围");
        }
        List<String> products = productCodes.stream().distinct().sorted().toList();
        if (products.size() > MAX_BATCHES) {
            throw new CheckedException("生产批量策略单次查询最多500个产品");
        }
        LocalDateTime effective = LocalDateTime.now();
        R<MdmProductionLotPolicyCatalogDTO> response;
        try {
            response = policyService.catalog(new MdmProductionLotPolicyCatalogQueryDTO()
                    .setFactoryCode(factoryCode).setProductCodes(products).setEffectiveTime(effective));
        } catch (Exception ex) {
            throw new CheckedException("MDM生产批量策略服务不可用，MPS已故障关闭");
        }
        if (response == null || !response.isOk() || response.getData() == null
                || response.getData().getPolicyByProduct() == null
                || StrUtil.isBlank(response.getData().getEvidenceFingerprint())) {
            throw new CheckedException("MDM生产批量策略目录不可核验，MPS已故障关闭");
        }
        Map<String, MdmProductionLotPolicyEntity> policies = new LinkedHashMap<>(
                response.getData().getPolicyByProduct());
        List<String> missing = response.getData().getProductsWithoutPolicy();
        // 缺失集合也是权威事实，不能把返回半份目录当作“其余产品未配置”后绕过正式约束。
        requireCompleteCatalog(factoryCode, products, policies, missing, effective);
        var modes = materialQuantities.load(factoryCode, products);
        List<String> wholeProducts = products.stream()
                .filter(code -> modes.get(code) == MaterialInboundAllocationMode.WHOLE_IN_ORDER)
                .toList();
        String fingerprint = response.getData().getEvidenceFingerprint();
        // 全部可分割时仍可复核旧候选。任一产品改为整件后，原冻结依据即失效。
        if (!wholeProducts.isEmpty()) {
            fingerprint = PlnMpsExecutionEvidenceReader.hash(JSONUtil.toJsonStr(List.of(fingerprint, wholeProducts)));
        }
        return new Catalog(Collections.unmodifiableMap(policies), List.copyOf(missing),
                Set.copyOf(wholeProducts), fingerprint);
    }

    /**
     * 正式提交和复核均调用，防止页面绕过和策略换版后的陈旧批准。
     */
    public Catalog validate(String factoryCode, List<PlnMpsLineEntity> lines) {
        Catalog catalog = load(factoryCode, lines.stream().map(PlnMpsLineEntity::getProductCode).toList());
        List<String> violations = new ArrayList<>();
        for (PlnMpsLineEntity line : lines) {
            MdmProductionLotPolicyEntity policy = catalog.policies.get(line.getProductCode());
            String violation = violation(line.getPlanQuantity(), policy, catalog.whole(line.getProductCode()));
            if (violation != null) {
                violations.add(line.getDemandNo() + "#" + line.getBucketNo() + " 物料[" + line.getProductCode()
                        + "] 计划日 " + line.getPlannedDate() + "：" + violation);
            }
        }
        if (!violations.isEmpty()) {
            throw new CheckedException("MPS生产批量不符合正式策略：" + String.join("；", violations));
        }
        return catalog;
    }

    /** 核验单个候选时间桶。整件限制在没有独立批量策略时同样生效。 */
    String violation(BigDecimal quantity, MdmProductionLotPolicyEntity policy, boolean whole) {
        if (quantity == null || quantity.signum() <= 0) {
            return "批量必须大于0";
        }
        if (whole && quantity.stripTrailingZeros().scale() > 0) {
            return "数量" + text(quantity) + "含小数，整件物料须按整数编制";
        }
        if (policy == null) {
            return null;
        }
        if (quantity.compareTo(policy.getMinimumBatchQuantity()) < 0) {
            return "数量" + text(quantity) + "小于最小批量" + text(policy.getMinimumBatchQuantity());
        }
        if (quantity.compareTo(policy.getMaximumBatchQuantity()) > 0) {
            return "数量" + text(quantity) + "大于最大批量" + text(policy.getMaximumBatchQuantity());
        }
        if (quantity.remainder(policy.getBatchMultiple()).compareTo(BigDecimal.ZERO) != 0) {
            return "数量" + text(quantity) + "不是整批倍数" + text(policy.getBatchMultiple()) + "的整数倍";
        }
        return null;
    }

    /**
     * 从正式批量上下限和物料口径推导可用批量。没有可执行批量时仍保留上下限供计划员诊断。
     * 没有正式策略时最大值取本次需求量，允许在窗口内按可用产能拆分。
     */
    PlnMpsLotRange range(BigDecimal quantity, MdmProductionLotPolicyEntity policy, boolean whole) {
        BigDecimal multiple = policy == null ? BigDecimal.ONE.scaleByPowerOfTen(-SCALE) : policy.getBatchMultiple();
        BigDecimal step = multiple;
        if (whole) {
            // 倍数约分为 a/b，整件与该倍数的最小公共步长为 a。例如 1.5 件的合法整件批量是 3、6……
            BigDecimal exact = multiple.stripTrailingZeros();
            BigInteger divisor = BigInteger.TEN.pow(Math.max(0, exact.scale()));
            BigInteger numerator = exact.multiply(new BigDecimal(divisor)).toBigIntegerExact();
            step = new BigDecimal(numerator.divide(numerator.gcd(divisor)));
        }
        BigDecimal minimum = policy == null ? step : policy.getMinimumBatchQuantity();
        BigDecimal maximum = policy == null ? quantity : policy.getMaximumBatchQuantity();
        BigDecimal economic = policy == null ? quantity : policy.getEconomicBatchQuantity();
        return new PlnMpsLotRange(step, minimum, maximum, economic);
    }

    private void requireCompleteCatalog(String factory, List<String> products,
                                        Map<String, MdmProductionLotPolicyEntity> policies,
                                        List<String> missing, LocalDateTime effective) {
        Long tenant = TenantContextHolder.getTenantId();
        if (tenant == null || tenant <= 0 || TenantContextHolder.getTenantSkip() || missing == null
                || new HashSet<>(missing).size() != missing.size()
                || missing.stream().anyMatch(StrUtil::isBlank)) {
            throw new CheckedException("MDM生产批量目录缺失产品或租户依据不可核验");
        }
        Set<String> covered = new HashSet<>(policies.keySet());
        if (!Collections.disjoint(covered, missing)) {
            throw new CheckedException("MDM生产批量目录同时将同一产品标为已配置和未配置");
        }
        covered.addAll(missing);
        if (!covered.equals(new HashSet<>(products))) {
            throw new CheckedException("MDM生产批量目录未精确覆盖请求产品范围，MPS已故障关闭");
        }
        for (Map.Entry<String, MdmProductionLotPolicyEntity> entry : policies.entrySet()) {
            MdmProductionLotPolicyEntity policy = entry.getValue();
            requireValidPolicy(policy);
            if (!Objects.equals(entry.getKey(), policy.getProductCode())
                    || !Objects.equals(factory, policy.getFactoryCode())
                    || !Objects.equals(tenant, policy.getTenantId())
                    || StrUtil.isBlank(policy.getPolicyNo()) || policy.getValidStartTime() == null
                    || policy.getValidStartTime().isAfter(effective)
                    || (policy.getValidEndTime() != null && !policy.getValidEndTime().isAfter(effective))) {
                throw new CheckedException("MDM生产批量策略产品、组织或有效期不一致，MPS已故障关闭");
            }
        }
    }

    private void requireValidPolicy(MdmProductionLotPolicyEntity policy) {
        boolean valid = policy != null && policy.getId() != null && policy.getVersionNo() != null
                && policy.getVersionNo() > 0 && "ACTIVE".equals(policy.getStatus())
                && positive(policy.getMinimumBatchQuantity()) && positive(policy.getEconomicBatchQuantity())
                && positive(policy.getMaximumBatchQuantity()) && positive(policy.getBatchMultiple())
                && policy.getMinimumBatchQuantity().compareTo(policy.getEconomicBatchQuantity()) <= 0
                && policy.getEconomicBatchQuantity().compareTo(policy.getMaximumBatchQuantity()) <= 0
                && policy.getMinimumBatchQuantity().remainder(policy.getBatchMultiple()).signum() == 0
                && policy.getEconomicBatchQuantity().remainder(policy.getBatchMultiple()).signum() == 0
                && policy.getMaximumBatchQuantity().remainder(policy.getBatchMultiple()).signum() == 0;
        if (!valid) throw new CheckedException("MDM返回了不合法的正式生产批量策略，MPS已故障关闭");
    }

    private boolean positive(BigDecimal value) {
        return value != null && value.signum() > 0 && value.stripTrailingZeros().scale() <= SCALE
                && value.stripTrailingZeros().precision() - value.stripTrailingZeros().scale() <= 14;
    }

    private String text(BigDecimal value) {
        return value == null ? "" : value.stripTrailingZeros().toPlainString();
    }

    public record Catalog(Map<String, MdmProductionLotPolicyEntity> policies,
                          List<String> productsWithoutPolicy,
                          Set<String> wholeProducts, String evidenceFingerprint) {

        /** 产品范围在目录加载时已核全，此集合仅索引其中按整件执行的物料。 */
        boolean whole(String product) {
            return wholeProducts.contains(product);
        }
    }
}
