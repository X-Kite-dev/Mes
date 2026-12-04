package com.kitex.mom.mes.service.impl;

import com.kitex.mom.mdm.support.MdmPhysicalTransformStandardCodec;
import com.kitex.mom.mes.dto.MesPhysicalPositionSurveyDTO;
import com.kitex.mom.mes.dto.MesPhysicalTransformDTO;
import com.kitex.mom.mes.dto.MesPhysicalTransformSourceBundleDTO;
import com.kitex.mom.mes.enums.ReportModeEnum;
import com.kitex.mom.mes.mapper.MesPhysicalPositionSurveyMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/**
 * 从真实来源锁内核对一个母件、全部精确库存和逐位置当量。
 * 同质位置使用原整数件当量，联产位置按原派工冻结的逐板位规格量计算。
 */
@Service
@RequiredArgsConstructor
public class MesPhysicalPositionSurveyPrecheckService {
    private final MesPhysicalPositionSurveyCodec surveyCodec;
    private final MesPhysicalTransformCodec codec;
    private final MesPhysicalTransformSourceFreezeService sources;
    private final MesPhysicalPositionSurveyMapper surveys;

    /**
     * 真实FOR UPDATE观察不能标成PG只读事务；没有永久位置/claim/余额变更。
     * 观察结束释放锁，后续登记须服务器重新调用，不能保存客户端预检结果。
     */
    @PreAuthorize("@pms.hasPermission('mes_physicalTransform_operate')")
    @Transactional(rollbackFor = Exception.class)
    public MesPhysicalPositionSurveyDTO.Preview preview(String rawJson) {
        var body = surveyCodec.body(rawJson);
        var bundle = sources.lockAndRead(body.getSources().stream().map(MesPhysicalPositionSurveyDTO.Source::getStockId).toList());
        return validateLocked(rawJson, body, bundle);
    }

    /**
     * 仅消费服务器在本次真实写域/工单/来源锁内读取的包，不开放客户端bundle参数入口。
     */
    MesPhysicalPositionSurveyDTO.Preview validateLocked(String rawJson, MesPhysicalPositionSurveyDTO.Body body,
                                                        MesPhysicalTransformSourceBundleDTO bundle) {
        require(TransactionSynchronizationManager.isActualTransactionActive(), "位置预检必须沿本次服务器来源锁事务调用");
        require(body.getExpectedTenantId().equals(bundle.getTenantId())
                && body.getExpectedFactoryCode().equals(bundle.getFactoryCode())
                && body.getExpectedActorUserId().equals(bundle.getActorUserId()), "实际位置观察的租户/工厂/本人已改变");
        require(MesPhysicalTransformSourceFreezeService.BUNDLE_VERSION.equals(bundle.getVersion())
                && body.getSources().size() == bundle.getSources().size(), "位置采集服务器来源版本/全集不一致");
        boolean jointOutput = MesPhysicalPositionSurveyCodec.JOINT_VERSION.equals(body.getVersion());
        requireJointReady(body.getVersion());
        var sourceIds = new HashSet<String>();
        var equivalents = new TreeMap<String, BigDecimal>();
        var limitations = new LinkedHashSet<String>();
        String canonical = null;
        String material = null;
        String configuration = null;
        String standardId = null;
        String standardSha = null;
        String layoutCode = null;
        Set<String> rootReports = new HashSet<>();
        BigDecimal nativeTotal = BigDecimal.ZERO;
        BigDecimal effectiveReportQuantity = null;
        for (var input : body.getSources()) {
            var matching = bundle.getSources().stream().filter(entry -> input.getStockId().equals(entry.getStockId())).toList();
            require(matching.size() == 1, "每个精确来源必须唯一，不能按条码猜库存");
            var entry = matching.get(0);
            require(MesPhysicalTransformSourceFreezeService.SOURCE_VERSION.equals(entry.getSourceVersion())
                    && input.getExpectedFingerprint().equals(entry.getSourceFingerprint()), "原位置来源指纹已改变，请重新观察");
            require(entry.getPolicyConfiguration() != null && !MesPhysicalTransformPolicyValidator.NONE.equals(entry.getPolicyConfiguration())
                            && entry.getStandardId() != null && entry.getStandardFingerprint() != null,
                    "原派工缺真实冻结工程，不能用当前布局给旧NONE补转换依据");
            var policy = surveyPolicy(entry.getPolicyConfiguration(), jointOutput);
            require("DEPANEL".equals(policy.getOperationType()) && "PANEL".equals(policy.getInputObjectType())
                    && "SN".equals(policy.getOutputObjectType()), "位置记录须沿原PANEL至SN完整工程，不借包装/载具造母件");
            var fact = entry.getSource();
            require(fact != null && ReportModeEnum.TRANSFER_CARD == ReportModeEnum.fromCode(fact.getReportMode()),
                    "原母件须有实际流转卡身份，不能从数量批次或包装模式猜母件");
            codec.code(fact.getIdentifier(), "实际规范母件标识", 100);
            codec.id(fact.getSourceReportId());
            require(policy.getInputUnit().equals(fact.getUnit()), "实际母件库存单位与原工程不同");
            var sourceRaw = codec.objectDocument(entry.getSourceSnapshot(), MesPhysicalPositionSurveyCodec.MAX_DOCUMENT);
            var origin = codec.objectDocument(sourceRaw.path("originSnapshot").textValue(), MesPhysicalPositionSurveyCodec.MAX_DOCUMENT);
            require("EFFECTIVE".equals(sourceRaw.path("report").path("status").textValue())
                            && fact.getIdentifier().equals(sourceRaw.path("report").path("transferCode").textValue()),
                    "母件原报工已失效或规范标识不属于实际来源");
            require("WIP".equals(origin.path("stock").path("matDetailType").textValue())
                            && Objects.equals(fact.getMaterialCode(), sourceRaw.path("report").path("matCode").textValue())
                            && Objects.equals(fact.getUnit(), sourceRaw.path("report").path("reportUnit").textValue()),
                    "位置来源不是有原冻结物料/单位的真实在制库存，不能用未知旧单位解释实物");
            BigDecimal nativeQuantity = codec.quantity(fact.getQuantity(), false, "真实母件库存量");
            nativeTotal = nativeTotal.add(nativeQuantity);
            codec.amount(nativeTotal);
            String effective = sourceRaw.path("report").path("effectiveReportNum").textValue();
            if (effective == null) {
                effective = sourceRaw.path("report").path("reportNum").textValue();
            }
            BigDecimal reportQuantity = codec.quantity(effective, false, "原有效报工数量");
            if (effectiveReportQuantity == null) {
                effectiveReportQuantity = reportQuantity;
            } else {
                require(effectiveReportQuantity.compareTo(reportQuantity) == 0, "同母件原有效报工事实不一致");
            }
            var standard = sourceRaw.path("standard");
            require(standard.path("contentSnapshot").isTextual(), "原正式工程完整正文缺失");
            String standardRaw = standard.get("contentSnapshot").textValue();
            require(entry.getStandardFingerprint().equals(MdmPhysicalTransformStandardCodec.fingerprint(
                    MdmPhysicalTransformStandardCodec.VERSION, standardRaw)), "原工程全文SHA不一致");
            String currentLayout = codec.objectDocument(standardRaw, 4 * 1024 * 1024).path("positionLayoutCode").textValue();
            codec.code(currentLayout, "原实际工程布局", 100);
            if (configuration == null) {
                canonical = fact.getIdentifier();
                material = fact.getMaterialCode();
                configuration = entry.getPolicyConfiguration();
                standardId = entry.getStandardId();
                standardSha = entry.getStandardFingerprint();
                layoutCode = currentLayout;
            } else {
                require(Objects.equals(canonical, fact.getIdentifier()) && Objects.equals(material, fact.getMaterialCode())
                                && configuration.equals(entry.getPolicyConfiguration()) && standardId.equals(entry.getStandardId())
                                && standardSha.equals(entry.getStandardFingerprint()) && layoutCode.equals(currentLayout),
                        "一个母件的来源标识/物料/原完整工程不同，不能借同码合并多个对象");
            }
            BigDecimal amount = nativeQuantity.multiply(codec.quantity(policy.getEquivalenceFactor(), false, "原工程当量"));
            if (jointOutput) {
                surveyCodec.jointAmount(nativeQuantity);
                surveyCodec.jointAmount(amount);
            } else {
                codec.amount(amount);
                // V1 保留逐库存整数件当量；V2 的共同计量不是产出实物件数。
                require(amount.stripTrailingZeros().scale() <= 0, "本版每条精确库存须为整数SN当量，尚不支持跨库存分数重组");
            }
            equivalents.put(input.getStockId(), amount);
            sourceIds.add(input.getStockId());
            rootReports.add(fact.getSourceReportId());
            limitations.addAll(entry.getBlockingReasons());
        }
        // 旧来源合同只证明原报工根；多个根必须另有永久母件产生/全部分配事实，不能挑首根。
        require(rootReports.size() == 1, "多个原报工尚缺实际母件形成/分配依据，不能把同码报告猜成同一个母件");
        require(effectiveReportQuantity != null && nativeTotal.compareTo(effectiveReportQuantity) <= 0,
                "母件全部正量来源超过原有效产量，不能用重复库存凑位置或扩大PASS");
        for (var entry : bundle.getSources()) {
            require(sourceIds.containsAll(entry.getSource().getPeerStockIds()), "母件全部正量库存未选齐，不能只采集合格行遗漏隔离实物");
        }
        var policy = surveyPolicy(configuration, jointOutput);
        List<MesPhysicalPositionSurveyDTO.PositionSpecification> specifications =
                jointOutput ? positionSpecifications(policy) : List.of();
        var specificationsByCode = specifications.stream().collect(Collectors.toMap(
                MesPhysicalPositionSurveyDTO.PositionSpecification::positionCode, Function.identity()));
        var observedPositions = new HashSet<String>();
        var allocated = new TreeMap<String, BigDecimal>();
        int stocked = 0;
        int unstocked = 0;
        int missing = 0;
        int unknown = 0;
        for (var slot : body.getPositions()) {
            require(policy.getPositionCodes().contains(slot.getPositionCode()) && observedPositions.add(slot.getPositionCode()),
                    "位置不属于原完整布局或重复");
            if ("STOCKED".equals(slot.getPresence())) {
                BigDecimal total = BigDecimal.ZERO;
                for (var edge : slot.getAllocations()) {
                    BigDecimal amount = codec.quantity(edge.getQuantity(), false, "逐位来源当量");
                    total = total.add(amount);
                    allocated.merge(edge.getStockId(), amount, BigDecimal::add);
                    codec.amount(total);
                    codec.amount(allocated.get(edge.getStockId()));
                }
                if (jointOutput) {
                    var specification = specificationsByCode.get(slot.getPositionCode());
                    BigDecimal expected = codec.quantity(specification.equivalentQuantity(), false, "完整板位工程当量");
                    require(total.compareTo(expected) == 0,
                            "库存化位置 " + slot.getPositionCode() + " 的合计必须等于该位冻结的完整实物当量");
                } else {
                    require(total.compareTo(BigDecimal.ONE) == 0, "每个实际库存化位置必须是一个完整SN当量");
                }
                stocked++;
            } else if ("UNSTOCKED".equals(slot.getPresence())) {
                unstocked++;
            } else if ("MISSING".equals(slot.getPresence())) {
                missing++;
            } else {
                unknown++;
            }
        }
        require(observedPositions.equals(Set.copyOf(policy.getPositionCodes())), "必须明确完整布局每一位置，不按部分页面当完整母件");
        equivalents.forEach((id, amount) -> require(amount.compareTo(allocated.getOrDefault(id, BigDecimal.ZERO)) == 0,
                "精确库存" + id + "完整当量与全部真实位置分配不守恒；不能改旧量、造分数板或假报废位"));
        if (unstocked > 0) {
            limitations.add("现场声明存在未库存化实物；必须另有真实生产/不合格来源和隔离库存化事务，不能增加PASS或借合格库存");
            if (jointOutput) {
                limitations.add("当前联产观察可保存待核；异岗确认前须先处理未库存化实物，驳回或取消原观察后重新登记");
            }
        }
        if (unknown > 0) {
            limitations.add("存在尚未明确的实际位置，不能异人确认或默认GOOD/MISSING");
        }
        limitations.add("当前位置只读预检未保存永久原账，未完成异人确认、位置余额和全部质量/下游资格");
        var result = new MesPhysicalPositionSurveyDTO.Preview();
        result.setVersion(body.getVersion());
        result.setSurveySnapshot(rawJson);
        result.setSurveyFingerprint(codec.fingerprint(body.getVersion(), rawJson));
        result.setTenantId(bundle.getTenantId());
        result.setFactoryCode(bundle.getFactoryCode());
        result.setActorUserId(bundle.getActorUserId());
        result.setActorCode(bundle.getActorCode());
        result.setCanonicalIdentifier(canonical);
        result.setPhysicalObjectCount("1");
        result.setSourceBundle(bundle);
        result.setStandardId(standardId);
        result.setStandardFingerprint(standardSha);
        result.setLayoutCode(layoutCode);
        result.setPositions(body.getPositions());
        var equivalentTexts = new TreeMap<String, String>();
        equivalents.forEach((id, amount) -> equivalentTexts.put(id, codec.amount(amount)));
        result.setSourceEquivalents(equivalentTexts);
        result.setStockedPositionCount(Integer.toString(stocked));
        result.setUnstockedPositionCount(Integer.toString(unstocked));
        result.setMissingPositionCount(Integer.toString(missing));
        result.setUnknownPositionCount(Integer.toString(unknown));
        result.setLimitations(List.copyOf(limitations));
        result.setPersisted(false);
        result.setExecutionAvailable(false);
        result.setMessage("仅本次真实来源锁内的候选母件位置预检；现场存在状态仍是本人声明，未登记/异人确认/库存化/占用或转换，不是实物或质量放行凭证");
        var evidence = new TreeMap<String, Object>();
        String evidenceVersion = surveyCodec.evidenceVersion(body.getVersion());
        evidence.put("version", evidenceVersion);
        evidence.put("surveySnapshot", rawJson);
        evidence.put("surveyFingerprint", result.getSurveyFingerprint());
        evidence.put("sourceBundleSnapshot", bundle.getBundleSnapshot());
        evidence.put("sourceBundleFingerprint", bundle.getBundleFingerprint());
        evidence.put("canonicalIdentifier", canonical);
        evidence.put("physicalObjectCount", "1");
        evidence.put("standardId", standardId);
        evidence.put("standardFingerprint", standardSha);
        evidence.put("layoutCode", layoutCode);
        evidence.put("positions", body.getPositions());
        evidence.put("sourceEquivalents", equivalentTexts);
        evidence.put("limitations", result.getLimitations());
        if (jointOutput) {
            result.setEquivalentUnit(policy.getOutputUnit());
            result.setPositionSpecifications(specifications);
            evidence.put("equivalentUnit", policy.getOutputUnit());
            evidence.put("positionSpecifications", specifications);
        }
        String evidenceRaw = codec.snapshot(evidence);
        codec.objectDocument(evidenceRaw, MesPhysicalPositionSurveyCodec.MAX_EVIDENCE);
        result.setEvidenceSnapshot(evidenceRaw);
        result.setEvidenceFingerprint(codec.fingerprint(evidenceVersion, evidenceRaw));
        return result;
    }

    /**
     * V2 写入前核实真实数据库守卫。若只有旧章节，V1 查询、登记及决议沿原入口。
     */
    void requireJointReady(String protocol) {
        if (MesPhysicalPositionSurveyCodec.JOINT_VERSION.equals(protocol)) {
            require(Boolean.TRUE.equals(surveys.jointReadinessAvailable()) && Boolean.TRUE.equals(surveys.jointReady()),
                    "联产拆板的板位采集和异岗确认守卫尚未完整部署");
        }
    }

    /**
     * 定位采集协议必须匹配原冻结政策，拒绝用旧一件当量核算联产或借新协议解释旧工单。
     */
    MesPhysicalTransformDTO.Policy surveyPolicy(String configuration, boolean jointOutput) {
        var policy = jointOutput ? codec.previewPolicy(configuration) : codec.policy(configuration);
        require(!jointOutput || "MES_PHYSICAL_TRANSFORM_POLICY_V2".equals(policy.getVersion()),
                "联产板位观察必须来自原派工冻结的V2工程");
        return policy;
    }

    /**
     * 按原工程完整布局顺序投影每个板位，客户端无权指定物料、单位或换算系数。
     */
    List<MesPhysicalPositionSurveyDTO.PositionSpecification> positionSpecifications(MesPhysicalTransformDTO.Policy policy) {
        Map<String, MesPhysicalPositionSurveyDTO.PositionSpecification> byPosition = new HashMap<>();
        for (var specification : policy.getOutputSpecifications()) {
            String amount = surveyCodec.jointAmount(codec.quantity(specification.getEquivalenceFactor(), false, "板位工程当量"));
            for (String position : specification.getPositionCodes()) {
                var slot = new MesPhysicalPositionSurveyDTO.PositionSpecification(position, specification.getOutputSpecKey(),
                        specification.getMaterialCode(), specification.getUnit(), amount);
                require(byPosition.put(position, slot) == null, "联产工程板位对应多个产出规格");
            }
        }
        require(byPosition.keySet().equals(Set.copyOf(policy.getPositionCodes())), "联产工程板位规格未覆盖完整布局");
        return policy.getPositionCodes().stream().map(byPosition::get).toList();
    }
}
