package com.kitex.mom.qms.service.impl;

import static com.kitex.mom.qms.service.impl.QmsInspectionHistorySupport.require;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.qms.entity.QmsInspectionProcedureTaskEntity;
import com.kitex.mom.qms.mapper.QmsInspectionFirstPassQuantityReadMapper;
import com.kitex.mom.qms.mapper.QmsInspectionProcedureTaskMapper;
import com.kitex.mom.qms.mapper.QmsProcedureDispositionMapper;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Objects;

/** 定位实际工厂在册送检任务，用原单追溯聚合报工首判的证据缺口。 */
@Service
@RequiredArgsConstructor
public class QmsInspectionFirstPassSourceService {

    private static final DateTimeFormatter SECONDS = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss");

    private final QmsInspectionHistorySupport access;
    private final QmsInspectionProcedureTaskMapper tasks;
    private final QmsProcedureDispositionMapper parents;
    private final QmsInspectionFirstPassQuantityReadMapper quantities;

    /** 按任务建单时间查询当前在册来源；每次返回完整结果或要求缩小范围。 */
    public View find(String orderCode, LocalDateTime from, LocalDateTime to) {
        String factory = access.requireRead();
        Long tenant = TenantContextHolder.getTenantId();
        require(orderCode != null && !orderCode.isBlank() && orderCode.length() <= 100
                && orderCode.equals(orderCode.strip()), "请输入完整工单编码");
        require(from != null && to != null && from.isBefore(to) && from.getNano() == 0 && to.getNano() == 0
                && Duration.between(from, to).compareTo(Duration.ofDays(31)) <= 0,
                "送检建单时间须为有效的整秒区间，最长31天");
        var rows = tasks.selectList(Wrappers.<QmsInspectionProcedureTaskEntity>lambdaQuery()
                .select(QmsInspectionProcedureTaskEntity::getId, QmsInspectionProcedureTaskEntity::getSourceTaskCode,
                        QmsInspectionProcedureTaskEntity::getSourceRequestId, QmsInspectionProcedureTaskEntity::getProcessName,
                        QmsInspectionProcedureTaskEntity::getProcessCode, QmsInspectionProcedureTaskEntity::getBatchNo,
                        QmsInspectionProcedureTaskEntity::getNum, QmsInspectionProcedureTaskEntity::getStatus,
                        QmsInspectionProcedureTaskEntity::getCreateTime)
                .eq(QmsInspectionProcedureTaskEntity::getTenantId, tenant)
                .eq(QmsInspectionProcedureTaskEntity::getFactoryCode, factory)
                .eq(QmsInspectionProcedureTaskEntity::getOrderNo, orderCode)
                .eq(QmsInspectionProcedureTaskEntity::getDelFlag, "0")
                .ge(QmsInspectionProcedureTaskEntity::getCreateTime, from)
                .lt(QmsInspectionProcedureTaskEntity::getCreateTime, to)
                .orderByDesc(QmsInspectionProcedureTaskEntity::getCreateTime, QmsInspectionProcedureTaskEntity::getId)
                .last("LIMIT 101"));
        require(rows.size() <= 100, "送检任务超过100条，请缩小建单时间范围后再查");
        return new View(tenant.toString(), factory, orderCode, from.format(SECONDS), to.format(SECONDS),
                rows.stream().map(QmsInspectionFirstPassSourceService::candidate).toList());
    }

    private static Candidate candidate(QmsInspectionProcedureTaskEntity task) {
        return new Candidate(task.getId().toString(), task.getSourceTaskCode(), task.getSourceRequestId(),
                task.getProcessCode(), task.getProcessName(), task.getBatchNo(), task.getNum(), task.getStatus(),
                task.getCreateTime().format(SECONDS));
    }

    /**
     * 只读原送检任务的数量首判，批量首过数仅可从完备、尚能核回原报工的原判定返回。
     *
     * @param taskId 现场已经选中的实际检验任务主键
     * @param orderCode 所选工单编码，须与原检验任务逐项相同
     * @return 原报工、单位和覆盖状态，未知数量保持空
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public QuantityView quantity(long taskId, String orderCode) {
        return quantitySource(taskId, orderCode, null).view();
    }

    /**
     * 同一检验任务有多笔原报工时，只沿所选原报工返回完整原判定。
     * 未指定原报工时仍使用单原报工的既有入口。
     *
     * @param taskId 当前实际工厂的原检验任务主键
     * @param orderCode 本检验任务所属的原工单编码
     * @param reportId 原报工主键，兼容单原报工查询时可省略
     * @return 本原报工的已检、首判及当前归属
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public QuantityView quantity(long taskId, String orderCode, Long reportId) {
        return quantitySource(taskId, orderCode, reportId).view();
    }

    private QuantitySource quantitySource(long taskId, String orderCode, Long reportId) {
        String factory = access.requireRead();
        Long tenant = TenantContextHolder.getTenantId();
        require(taskId > 0 && (reportId == null || reportId > 0)
                && orderCode != null && !orderCode.isBlank() && orderCode.length() <= 100,
                "请选择当前工厂的原检验任务与工单");
        var task = parents.parent(taskId, tenant, factory);
        require(task != null && Objects.equals(task.getOrderNo(), orderCode), "该检验任务不属于所选工单");
        var fact = quantities.installed() ? quantities.read(tenant, factory, taskId, orderCode, task.getSourceRequestId()) : null;
        if (fact != null) {
            require(reportId == null || reportId.toString().equals(fact.reportId()), "所选原报工不属于本次检验首判");
            return new QuantitySource(singleQuantity(task, fact, tenant, factory, orderCode), false);
        }
        boolean mergedAvailable = quantities.mergedAvailable();
        if (reportId != null && mergedAvailable) {
            var merged = quantities.mergedReport(tenant, factory, taskId, reportId);
            if (merged != null) {
                require(Long.toString(taskId).equals(merged.taskId()) && reportId.toString().equals(merged.reportId())
                        && Objects.equals(task.getSourceRequestId(), merged.sourceRequestId()), "所选原报工不属于本次检验首判");
                return new QuantitySource(mergedQuantity(merged, tenant, factory, orderCode), true);
            }
        }
        String reason = "本次检验没有采样前冻结的整笔报工全检凭证";
        if (reportId != null) {
            reason = "本次检验没有采样前冻结的所选报工全检凭证";
        } else if (mergedAvailable) {
            reason = "本次检验没有单笔报工全检凭证。合批首判请从所选原报工打开";
        }
        return new QuantitySource(new QuantityView(tenant.toString(), factory, orderCode, Long.toString(taskId), "NOT_RECORDED",
                null, null, task.getSourceRequestId(), null, null, null, null, null, reason, false, null), false);
    }

    private QuantityView singleQuantity(QmsInspectionProcedureTaskEntity task, QmsInspectionFirstPassQuantityReadMapper.Evidence fact,
            Long tenant, String factory, String orderCode) {
        long taskId = task.getId();
        boolean judged = fact.firstJudgedAt() != null;
        var byUnit = judged && quantities.unitInstalled() ? quantities.unitDecision(tenant, factory, taskId) : null;
        if (byUnit != null) {
            require(Objects.equals(byUnit.inspected(), fact.quantity()) && byUnit.passed() >= 0 && byUnit.failed() >= 0
                    && (long) byUnit.passed() + byUnit.failed() == byUnit.inspected(), "原批内首判的已检和不良数量不守恒");
        }
        Integer passed = byUnit == null ? fact.passedQuantity() : Integer.valueOf(byUnit.passed());
        Integer failed = byUnit == null ? fact.failedQuantity() : Integer.valueOf(byUnit.failed());
        boolean verified = fact.current() && judged && passed != null && failed != null;
        String state = "PENDING";
        String reason = fact.reason();
        if (!fact.current()) {
            state = "SOURCE_CHANGED";
            reason = "原报工数量、实送或归属已变化，首判原件保留，当前量待核";
        } else if (verified) {
            state = "VERIFIED";
            reason = null;
        } else if (!judged) {
            reason = "已冻结实送份额，尚未取得同一份额的可核验首次全检结果";
        }
        return new QuantityView(tenant.toString(), factory, orderCode, Long.toString(taskId), state, fact.reportId(),
                fact.routeNodeCode(), fact.sourceRequestId(), fact.unit(), judged ? fact.quantity().toString() : null,
                verified ? passed.toString() : null, verified ? failed.toString() : null,
                fact.firstJudgedAt(), reason, verified && byUnit != null,
                verified && byUnit != null ? byUnit.firstFailedUnit() : null);
    }

    /** 合批原件按本报工独立守恒，今日本源变化时仍可查原判定时刻但不能沿用数量。 */
    private QuantityView mergedQuantity(QmsInspectionFirstPassQuantityReadMapper.MergedEvidence fact, Long tenant,
            String factory, String orderCode) {
        boolean judged = fact.firstJudgedAt() != null;
        boolean measured = fact.passed() != null || fact.failed() != null;
        require(fact.quantity() != null && fact.quantity() > 0 && fact.quantity() <= 5000
                && (!measured || judged && fact.passed() != null && fact.failed() != null
                    && fact.passed() >= 0 && fact.failed() >= 0 && (long) fact.passed() + fact.failed() == fact.quantity()),
                "合批原报工的首判数量不守恒");
        Integer firstFailed = fact.firstFailedUnit();
        require(firstFailed == null ? !measured || fact.failed() == 0
                : measured && fact.failed() > 0 && firstFailed > 0 && firstFailed <= fact.quantity(),
                "合批原报工的首个不良件序不在原范围内");
        boolean verified = fact.current() && judged && measured;
        String state = "PENDING";
        String reason = "该原报工尚未取得完整的首次全检结果";
        if (!fact.current()) {
            state = "SOURCE_CHANGED";
            reason = "原报工数量、实送或归属已变化，首判原件保留，当前量待核";
        } else if (verified) {
            state = "VERIFIED";
            reason = null;
        }
        return new QuantityView(tenant.toString(), factory, orderCode, fact.taskId(), state, fact.reportId(),
                fact.routeNodeCode(), fact.sourceRequestId(), fact.unit(), judged ? fact.quantity().toString() : null,
                verified ? fact.passed().toString() : null, verified ? fact.failed().toString() : null,
                fact.firstJudgedAt(), reason, verified, verified ? firstFailed : null);
    }

    /** 在同一组织快照下按编号查看已核实的原件样本。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public UnitView unit(long taskId, String orderCode, int ordinal) {
        return readUnit(taskId, orderCode, ordinal, null);
    }

    /** 在同一快照下验证所选原报工的件序，合批时仅读取属于该报工的原检项样本。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public UnitView unit(long taskId, String orderCode, int ordinal, Long reportId) {
        return readUnit(taskId, orderCode, ordinal, reportId);
    }

    private UnitView readUnit(long taskId, String orderCode, int ordinal, Long reportId) {
        var source = quantitySource(taskId, orderCode, reportId);
        var view = source.view();
        require(view.unitTracked(), "本次送检没有可查看的按件首判原件");
        require(ordinal > 0 && ordinal <= Integer.parseInt(view.inspectedQuantity()), "件序超出本次原实送范围");
        Long tenant = TenantContextHolder.getTenantId();
        var checks = source.merged()
                ? quantities.mergedUnitChecks(tenant, view.factoryCode(), taskId, reportId, ordinal)
                : quantities.unitChecks(tenant, view.factoryCode(), taskId, ordinal);
        require(!checks.isEmpty(), "该件缺少原生检项样本，不能确认首判");
        return new UnitView(view.tenantId(), view.factoryCode(), view.orderCode(), view.taskId(), view.reportId(),
                ordinal, checks.stream().allMatch(QmsInspectionFirstPassQuantityReadMapper.UnitCheck::qualified), checks);
    }

    private record QuantitySource(QuantityView view, boolean merged) {
    }

    /** 只展示一笔准确来源的正式全检证据，不在本选单计算跨报工比率。 */
    public record QuantityView(
            /** 实际已授权租户完整文本。 */ String tenantId,
            /** 实际已授权工厂编号。 */ String factoryCode,
            /** 原工单编码。 */ String orderCode,
            /** 原检验任务主键文本。 */ String taskId,
            /** VERIFIED已核、PENDING待证据、SOURCE_CHANGED原范围已变、NOT_RECORDED无冻结账。 */ String state,
            /** MES原报工号，历史未冻结时为空。 */ String reportId,
            /** 冻结的稳定工序节点。 */ String routeNodeCode,
            /** 原报检请求号。 */ String sourceRequestId,
            /** 原实物计量单位。 */ String unit,
            /** 完整首次实际受检数量，文本，无正式原件时为空。 */ String inspectedQuantity,
            /** 该原件首次合格量，文本，待核时为空。 */ String passedQuantity,
            /** 该原件首次不合格量，文本，待核时为空。 */ String failedQuantity,
            /** 首次正式结果的原 UTC 时刻，无结果时为空。 */ String firstJudgedAt,
            /** 未核定或原量变化的业务原因。 */ String reason,
            /** 是否具备可核验的按批内件序首判原件。 */ boolean unitTracked,
            /** 本原报工第一件不良的件序，无不良时为空。 */ Integer firstFailedUnit) {
    }

    /** 实际工厂内一件物料的首次检验及其逐检项原始采样。 */
    public record UnitView(
            /** 原任务实际租户ID文本。 */ String tenantId,
            /** 原任务实际工厂编码。 */ String factoryCode,
            /** 原工单编码。 */ String orderCode,
            /** 原检验任务ID文本。 */ String taskId,
            /** 原数量报工ID文本。 */ String reportId,
            /** 在实际冻结实物范围的编号。 */ int unitOrdinal,
            /** 各检项均首次合格时为真。 */ boolean qualified,
            /** 各检项真实样本及其首次判定。 */ List<QmsInspectionFirstPassQuantityReadMapper.UnitCheck> checks) {
    }

    /**
     * 当前实际组织在明确窗口内的在册送检任务。
     *
     * @param tenantId 当前实名岗位的实际租户，主键按十进制文本传输
     * @param factoryCode 已核验读取权限的实际工厂编码
     * @param orderCode 与在册检验任务精确匹配的生产工单编码
     * @param createdFrom QMS任务建单时间起点，含该时刻，按QMS建单本地时间表示
     * @param createdTo QMS任务建单时间终点，不含该时刻，按QMS建单本地时间表示
     * @param tasks 此工厂、工单和时间内的完整在册任务列表，可为空
     */
    public record View(
            String tenantId,
            String factoryCode,
            String orderCode,
            String createdFrom,
            String createdTo,
            List<Candidate> tasks) {}

    /**
     * 在册工序检验任务，可沿任务主键查询冻结送检依据和留存判定。
     *
     * @param taskId 当前实际组织的QMS检验任务主键，按十进制文本传输
     * @param operationCode 任务登记的MES工序任务编码，手工或历史任务可缺失
     * @param sourceRequestId 任务登记的来源永久请求号，手工或历史任务可缺失
     * @param processCode 任务登记的主工序编码，可缺失
     * @param processName 任务登记的主工序名称，可缺失
     * @param batchNo 任务登记的送检批次，可缺失
     * @param currentSubmittedQuantity 当前任务送检量，以该受检物料原送检单位计，可缺失；单位沿原送检依据核对
     * @param status 当前任务状态，WAIT待检测、RUNNING执行中、UNHANDLED未处理、FINISHED已完成；历史异常值原样返回
     * @param createdAt QMS任务建单的本地时间，用整秒精度显示
     */
    public record Candidate(
            String taskId,
            String operationCode,
            String sourceRequestId,
            String processCode,
            String processName,
            String batchNo,
            Integer currentSubmittedQuantity,
            String status,
            String createdAt) {}
}
