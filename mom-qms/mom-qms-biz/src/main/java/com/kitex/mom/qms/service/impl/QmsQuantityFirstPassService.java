package com.kitex.mom.qms.service.impl;

import static com.kitex.mom.qms.service.impl.QmsInspectionHistorySupport.require;

import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.api.feign.RemoteMesTaskService;
import com.kitex.mom.mes.dto.MesDispatchReportOutputDTO.HandoverSource;
import com.kitex.mom.qms.dto.QmsInspectionSamples;
import com.kitex.mom.qms.dto.QmsQuantityUnitContext;
import com.kitex.mom.qms.dto.QmsQuantityUnitContext.State;
import com.kitex.mom.qms.dto.inspection.InspectionProcedureSourceContract;
import com.kitex.mom.qms.entity.QmsInspectionProcedureItemResultRecordEntity;
import com.kitex.mom.qms.entity.QmsInspectionProcedureTaskEntity;
import com.kitex.mom.qms.mapper.QmsMergedQuantityFirstPassMapper;
import com.kitex.mom.qms.mapper.QmsProcedureDispositionMapper;
import com.kitex.mom.qms.mapper.QmsQuantityFirstPassMapper;
import com.kitex.mom.qms.mapper.QmsQuantityFirstPassMapper.Handover;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** 在原工序检验事务内核实数量报工首样范围和首判，复用实际交接及检验结果。 */
@Service
@RequiredArgsConstructor
public class QmsQuantityFirstPassService {

    private static final int MAX_SAMPLES = 5000;
    private static final String PROCEDURE = "PROCEDURE";
    private static final String MERGED_UNAVAILABLE = "原报工的首判范围暂不可核实，请重新读取原检验任务";

    private final QmsQuantityFirstPassMapper mapper;
    private final QmsInspectionBasisService bases;
    private final RemoteMesTaskService mes;
    private final QmsInspectionHistorySupport access;
    private final QmsProcedureDispositionMapper parents;
    private final QmsMergedQuantityFirstPassMapper merged;

    /**
     * 当前实际工厂按原检验任务回读序号。已采集的原件优先于当前状态，供断线和检验完成后核对。
     *
     * @param taskId 实际工厂工序检验任务主键
     * @return 原冻结批量或当前可用性，以及已占用的真实检项序号
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public QmsQuantityUnitContext ordinalContext(Long taskId) {
        String factory = access.requireRead();
        Long tenant = TenantContextHolder.getTenantId();
        require(taskId != null && taskId > 0, "工序检验任务编号无效");
        var task = parents.parent(taskId, tenant, factory);
        require(task != null, "当前实际组织不存在工序检验任务");

        var mergedView = mergedOrdinalContext(task);
        if (mergedView != null) {
            return mergedView;
        }

        boolean installed = mapper.ordinalInstalled();
        if (installed) {
            var entries = mapper.ordinalEntries(tenant, factory, taskId);
            if (!entries.isEmpty()) {
                Integer quantity = mapper.sealQuantity(tenant, factory, taskId);
                require(quantity != null && quantity > 0 && entries.size() <= MAX_SAMPLES,
                        "批内序号原件或范围不完整，请核对原任务");
                String reason = writable(task) && (!ordinalReady() || !ready()
                        || !mapper.sourceCurrent(tenant, factory, taskId))
                        ? "原送检范围已变化或暂不可核实，请核对后继续录入" : null;
                return new QmsQuantityUnitContext(tenant.toString(), factory, taskId.toString(), State.ACTIVE,
                        quantity, List.copyOf(entries), reason);
            }
        }
        if (installed && ordinalReady() && writable(task) && automatic(task) && ready() && candidate(task) != null) {
            return new QmsQuantityUnitContext(tenant.toString(), factory, taskId.toString(), State.AVAILABLE,
                    task.getNum(), List.of(), null);
        }
        return new QmsQuantityUnitContext(tenant.toString(), factory, taskId.toString(), State.UNAVAILABLE,
                null, List.of(), installed ? "仅未开始采样的整笔数量报工全检可启用批内实物序号" : "批内实物序号尚未启用");
    }

    /** 已冻结的合批保留原件序和范围供完成后回读，不能降级为单笔或匿名采样。 */
    private QmsQuantityUnitContext mergedOrdinalContext(QmsInspectionProcedureTaskEntity task) {
        if (!merged.installed()) {
            return null;
        }
        boolean sealed = merged.sealed(task.getTenantId(), task.getFactoryCode(), task.getId());
        if (!sealed && (!writable(task) || !automatic(task))) {
            return null;
        }
        var context = mergedContext(task);
        if (sealed) {
            require(context != null && context.sealed(), MERGED_UNAVAILABLE);
        } else {
            if (context == null || !context.current() || !merged.captureCallable()) {
                return null;
            }
            require(!context.sealed() && Objects.equals(task.getNum(), context.quantity()), MERGED_UNAVAILABLE);
        }
        String reason = sealed && writable(task) && (!context.current() || !merged.captureCallable()) ? MERGED_UNAVAILABLE : null;
        return new QmsQuantityUnitContext(task.getTenantId().toString(), task.getFactoryCode(), task.getId().toString(),
                sealed ? State.ACTIVE : State.AVAILABLE, context.quantity(), context.entries(), reason,
                context.token(), context.origins());
    }

    /**
     * 在原任务行锁下准备本次采样。普通采样保留第537节逻辑，启用序号后须逐条带同一批内编号。
     * 返回原冻数量作为本次请求的序号上限，普通采集返回空。
     */
    Integer prepareSamples(QmsInspectionProcedureTaskEntity task, boolean requestedOrdinal, String quantityOriginToken) {
        var mergedQuantity = prepareMerged(task, requestedOrdinal, quantityOriginToken);
        if (mergedQuantity != null) {
            return mergedQuantity;
        }
        boolean installed = mapper.ordinalInstalled();
        long tenant = task.getTenantId();
        String factory = task.getFactoryCode();
        long taskId = task.getId();
        if (!requestedOrdinal) {
            require(!installed || !mapper.ordinalActive(tenant, factory, taskId), "该任务已使用批内实物序号，请为每条检项结果填写序号");
            beforeSample(task);
            return null;
        }
        require(installed && ordinalReady() && ready(), "批内实物序号暂不可用，请核对数据库版本及原检验任务");
        if (!mapper.ordinalActive(tenant, factory, taskId)) {
            beforeSample(task);
        }
        Integer quantity = mapper.sealQuantity(tenant, factory, taskId);
        require(quantity != null && quantity > 0 && mapper.sourceCurrent(tenant, factory, taskId),
                "仅原送检范围一致且已冻结整笔数量的首轮全检可使用批内序号");
        return quantity;
    }

    /** 首样只认操作者读到的原报工范围指纹；锁内重核失败须整次拒绝，不能重新划分件序。 */
    private Integer prepareMerged(QmsInspectionProcedureTaskEntity task, boolean requestedOrdinal, String token) {
        if (!merged.installed()) {
            require(token == null, MERGED_UNAVAILABLE);
            return null;
        }
        boolean sealed = merged.sealed(task.getTenantId(), task.getFactoryCode(), task.getId());
        if (!sealed && token == null) {
            return null;
        }
        require(requestedOrdinal && hash(token), "请逐条填写实物序号，并使用当前显示的原报工范围");
        var context = mergedContext(task);
        require(context != null && context.sealed() == sealed && context.current() && token.equals(context.token())
                && Objects.equals(task.getNum(), context.quantity()) && merged.captureCallable(), MERGED_UNAVAILABLE);
        // 首样建立原范围；后续请求在保存任何样本前锁定并核实同一批的全部原报工。
        require(merged.seal(task.getTenantId(), task.getFactoryCode(), task.getId(), token, SecurityUtils.getUser().getId()),
                MERGED_UNAVAILABLE);
        return context.quantity();
    }

    private QmsMergedQuantityContext mergedContext(QmsInspectionProcedureTaskEntity task) {
        return merged.contextCallable() ? QmsMergedQuantityContext.read(merged.context(task.getTenantId(),
                task.getFactoryCode(), task.getId())) : null;
    }

    private boolean mergedSealed(QmsInspectionProcedureTaskEntity task) {
        return merged.installed() && merged.sealed(task.getTenantId(), task.getFactoryCode(), task.getId());
    }

    /** 调用方已持原任务锁，录入值必须在原交接整件数内；混填请求整体拒绝。 */
    void requireOrdinal(Integer ordinal, Integer quantity) {
        if (quantity != null) {
            require(ordinal != null && ordinal >= 1 && ordinal <= quantity, "每条检项结果须填写原送检数量范围内的实物序号");
        }
    }

    /** 绑定刚保存的实际样本。数据库会核验同事务原件与检项序号占用，失败时原采样随事务回滚。 */
    void bindOrdinal(QmsInspectionProcedureTaskEntity task, QmsInspectionProcedureItemResultRecordEntity sample, Integer ordinal) {
        if (ordinal == null) {
            return;
        }
        require(sample.getId() != null && sample.getDetailId() != null, "原样本缺少主键，无法绑定批内实物序号");
        long actor = SecurityUtils.getUser().getId();
        boolean added = mergedSealed(task)
                ? merged.mark(task.getTenantId(), task.getFactoryCode(), task.getId(), sample.getDetailId(), sample.getId(), ordinal, actor)
                : mapper.markOrdinal(task.getTenantId(), task.getFactoryCode(), task.getId(), sample.getDetailId(), sample.getId(), ordinal, actor);
        require(added,
                "该检项的实物序号已占用，或原送检及样本状态已变化，请重新读取原任务");
    }

    /** 逐件码与批内序号各自沿原样本入账；一个实际任务只能采用已开始的采样方式。 */
    void requirePieceCaptureCompatible(QmsInspectionProcedureTaskEntity task) {
        require(!mergedSealed(task) && !ordinalActive(task), "该任务已使用批内实物序号，请继续从原批内采集入口录入");
    }

    /** 已持原任务行锁且将保存首样时，尝试冻结唯一整笔原数量报工。 */
    void beforeSample(QmsInspectionProcedureTaskEntity task) {
        if (!automatic(task) || !ready()) {
            return;
        }
        Candidate candidate = candidate(task);
        if (candidate != null) {
            mapper.seal(task.getTenantId(), task.getFactoryCode(), task.getId(), candidate.handover(), candidate.routeNode(),
                    task.getNum(), bases.currentFingerprint(PROCEDURE, task.getId()), SecurityUtils.getUser().getId());
        }
    }

    /** 原任务尚无样本且只有一笔正式整批送检时，核实实际单位、冻结方案和MES原报工。 */
    private Candidate candidate(QmsInspectionProcedureTaskEntity task) {
        long tenant = task.getTenantId();
        String factory = task.getFactoryCode();
        long taskId = task.getId();
        var rows = mapper.firstHandover(tenant, factory, taskId);
        if (rows.size() != 1) {
            return null;
        }
        var handover = rows.get(0);
        if (handover.quantity() != task.getNum()
                || !Objects.equals(task.getSourceRequestId(), handover.sourceRequestId())
                || !Objects.equals(task.getLabelType(), handover.stage())
                || !Objects.equals(task.getSourceRequestFingerprint(), handover.sourceFingerprint())
                || !hash(handover.mesFingerprint())
                || !handover.mesFingerprint().equals(handover.minMesFingerprint())) {
            return null;
        }
        var original = frozenFull(task);
        if (original == null || !Objects.equals(handover.unit(), original.productionContext().quantityUnit())) {
            return null;
        }
        var source = source(task, handover);
        if (!sameWholeSource(task, handover, source, original.productionContext().routeNodeCode())) {
            return null;
        }
        return new Candidate(handover, source.routeNodeCode());
    }

    /** 保存原生RESULT后，同事务用正式样本确定整笔原数量报工的首判结果或可解释的未定量状态。 */
    void afterFirstResult(QmsInspectionProcedureTaskEntity task, List<QmsInspectionSamples> samples) {
        if (mergedSealed(task)) {
            require(merged.captureCallable() && merged.finalizeReports(task.getTenantId(), task.getFactoryCode(), task.getId(),
                    SecurityUtils.getUser().getId()), "无法核实全部原报工的同次首判，原检验结果未提交");
            return;
        }
        boolean ordinal = ordinalActive(task);
        require(!ordinal || (ordinalReady() && automatic(task) && ready()), "已采集批内实物序号，当前不能核实首判原件");
        if (!automatic(task) || !ready()) {
            return;
        }
        long tenant = task.getTenantId();
        String factory = task.getFactoryCode();
        long taskId = task.getId();
        if (!mapper.hasSeal(tenant, factory, taskId)) {
            require(!ordinal, "批内实物序号缺少原实送冻结范围");
            return;
        }
        var original = frozenFull(task);
        int quantity = task.getNum();
        if (original == null || samples.size() != original.bindings().size()
                || samples.stream().anyMatch(sample -> sample.total() != quantity || sample.undetermined() != 0)) {
            require(!ordinal, "原全检方案或实际批内样本已变化，请核对首判原件");
            return;
        }
        var events = mapper.resultEvents(tenant, factory, taskId);
        if (events.size() != 1) {
            require(!ordinal, "批内实物序号只能沿唯一原首判写入");
            return;
        }
        if (ordinal) {
            var counts = mapper.ordinalCounts(tenant, factory, taskId);
            require(counts != null && counts.inspected() == quantity && counts.passed() >= 0 && counts.failed() >= 0
                    && (long) counts.passed() + counts.failed() == quantity, "批内样本与原检项未按同一实物序号全部核齐");
            String evidence = evidence(samples, null);
            require(mapper.finalizeOrdinal(tenant, factory, taskId, events.get(0), bases.currentFingerprint(PROCEDURE, taskId),
                    quantity, counts.passed(), counts.failed(), evidence), "批内实物首判原件已变化，请重新读取并核对原任务");
            return;
        }
        // 检项不合格集合的并集下界为最大单项不合格量，上界为各项合计与总量中较小者。
        // 上下界收敛才可数出不合格实物；检项之间未记录对照时保留未定量。
        long minFailed = samples.stream().mapToLong(QmsInspectionSamples::unqualified).max().orElseThrow();
        long maxFailed = Math.min(quantity, samples.stream().mapToLong(QmsInspectionSamples::unqualified).sum());
        Integer failed = minFailed == maxFailed ? Math.toIntExact(minFailed) : null;
        Integer passed = failed == null ? null : quantity - failed;
        String reason = failed == null ? "OVERLAPPING_UNQUALIFIED_ITEMS" : null;
        mapper.finalizeDecision(tenant, factory, taskId, events.get(0), bases.currentFingerprint(PROCEDURE, taskId),
                quantity, passed, failed, evidence(samples, reason));
    }

    private static String evidence(List<QmsInspectionSamples> samples, String reason) {
        var details = samples.stream().sorted(Comparator.comparing(QmsInspectionSamples::detailId))
                .map(sample -> new SampleFact(sample.detailId().toString(),
                        sample.total(), sample.unqualified(), sample.undetermined())).toList();
        return QmsInspectionBasisJson.write(new Evidence(SecurityUtils.getUser().getId().toString(), reason, details));
    }

    private boolean ordinalActive(QmsInspectionProcedureTaskEntity task) {
        return mapper.ordinalInstalled() && mapper.ordinalActive(task.getTenantId(), task.getFactoryCode(), task.getId());
    }

    private boolean ordinalReady() {
        return mapper.ordinalCallable() && mapper.ordinalReady();
    }

    private boolean ready() {
        return mapper.installed() && mapper.ready();
    }

    private static boolean automatic(QmsInspectionProcedureTaskEntity task) {
        return task.getSourceRequestId() != null
                && task.getSourceRequestId().startsWith(InspectionProcedureSourceContract.REQUEST_PREFIX)
                && task.getNum() != null && task.getNum() > 0 && task.getNum() <= MAX_SAMPLES
                && hash(task.getSourceRequestFingerprint());
    }

    private static boolean writable(QmsInspectionProcedureTaskEntity task) {
        return ("WAIT".equals(task.getStatus()) || "RUNNING".equals(task.getStatus()))
                && (task.getResult() == null || task.getResult().isBlank());
    }

    /** 必须持有冻结完整的原创建版本、原单位及覆盖实际整批的正式FULL检项。 */
    private QmsInspectionBasisService.Snapshot frozenFull(QmsInspectionProcedureTaskEntity task) {
        var view = bases.authorizedView(PROCEDURE, task.getId());
        var original = view.original();
        if (original == null || view.current().revision() != original.revision()
                || original.productionContext() == null || !"FROZEN".equals(original.productionContext().availability())
                || !"FULL".equals(original.plan().method()) || !Objects.equals(original.task().num(), task.getNum())
                || original.bindings().isEmpty() || (long) original.bindings().size() * task.getNum() > MAX_SAMPLES
                || original.bindings().stream().anyMatch(binding -> !Objects.equals(binding.totalNum(), task.getNum()))) {
            return null;
        }
        return original;
    }

    private HandoverSource source(QmsInspectionProcedureTaskEntity task, Handover handover) {
        try {
            var reply = mes.quantityInspectionOriginal(Long.toString(handover.arrangeId()), Long.toString(handover.reportId()),
                    task.getId().toString(), handover.sourceRequestId());
            return reply != null && reply.isOk() ? reply.getData() : null;
        } catch (RuntimeException unavailable) {
            // 首样事务可以继续检验；来源暂不可核验时，本任务不生成可计首判凭证。
            return null;
        }
    }

    private static boolean sameWholeSource(QmsInspectionProcedureTaskEntity task, Handover handover,
                                           HandoverSource source, String routeNode) {
        if (source == null || !source.awaiting() || !"QUANTITY".equals(source.reportMode())
                || !"NORMAL".equals(source.executionKind()) || !source.ordinaryProduction()
                || routeNode == null || !routeNode.equals(source.routeNodeCode())
                || !handover.mesFingerprint().equals(source.evidenceFingerprint())) {
            return false;
        }
        var origin = source.origin();
        var report = source.report();
        if (origin == null || report == null || report.balance() == null
                || !task.getTenantId().toString().equals(origin.tenantId())
                || !task.getFactoryCode().equals(origin.factoryCode())
                || !Objects.equals(task.getOrderNo(), origin.taskCode())
                || !Objects.equals(task.getSourceTaskCode(), origin.operationCode())
                || !Objects.equals(task.getMatCode(), report.materialCode())
                || !Long.toString(handover.arrangeId()).equals(origin.arrangeId())
                || !Long.toString(handover.reportId()).equals(origin.reportId())
                || origin.inspections() == null || origin.inspections().size() != 1) {
            return false;
        }
        var inspection = origin.inspections().get(0);
        var balance = report.balance();
        return task.getId().toString().equals(inspection.inspectionId())
                && Long.toString(handover.recordId()).equals(inspection.recordId())
                && handover.sourceRequestId().equals(inspection.sourceRequestId())
                && handover.stage().equals(inspection.stage())
                && origin.reportId().equals(balance.reportId())
                && handover.unit().equals(balance.unit())
                && quantity(balance.effective(), handover.quantity()) && quantity(balance.pending(), handover.quantity())
                && quantity(balance.released(), 0) && quantity(balance.rejected(), 0);
    }

    private static boolean quantity(String value, long expected) {
        return value != null && value.matches("[0-9]{1,20}(?:\\.[0-9]{1,20})?")
                && new BigDecimal(value).compareTo(BigDecimal.valueOf(expected)) == 0;
    }

    private static boolean hash(String value) {
        return value != null && value.matches("[0-9a-f]{64}");
    }

    /** 首样之前已经核实唯一交接原件及其原冻结稳定节点。 */
    private record Candidate(Handover handover, String routeNode) {}

    /**
     * @param actorId 本次原生首判操作人的主键文本
     * @param reason 检项存在交叠不确定时的原因代码，精确时为空
     * @param details 真实样本逐检项分组数量，数据库独立复核
     */
    private record Evidence(String actorId, String reason, List<SampleFact> details) {}

    /**
     * @param detailId 冻结检验项本次实例主键文本
     * @param total 该检项存储的真实整件样本数
     * @param unqualified 该检项存储的不合格样本数
     * @param undetermined 该检项存储的未判样本数，正式首判为零
     */
    private record SampleFact(String detailId, long total, long unqualified, long undetermined) {}
}
