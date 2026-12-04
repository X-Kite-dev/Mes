package com.kitex.mom.plan.service.impl;

import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mdm.dto.MdmFactoryPlanningPolicyDTO;
import com.kitex.mom.plan.dto.PlnApsCaseDTO;
import com.kitex.mom.plan.dto.PlnApsMesDispatchDTO;
import com.kitex.mom.plan.dto.PlnApsMesDispatchDTO.PlannedSource;
import com.kitex.mom.plan.dto.PlnFormalPlanContractDTO;
import com.kitex.mom.plan.entity.*;
import com.kitex.mom.plan.mapper.*;
import com.kitex.mom.plan.service.PlnApsCaseService;
import com.kitex.mom.plan.service.PlnApsDispatchService;
import com.kitex.mom.plan.service.PlnFactoryPlanningAuthorityService;
import com.kitex.mom.plan.service.PlnFormalPlanContractService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.*;

/**
 * PLAN 到 MES 的事务 Outbox 实现。
 */
@Service
@RequiredArgsConstructor
public class PlnApsDispatchServiceImpl
        extends ServiceImpl<PlnApsMesDispatchOutboxMapper, PlnApsMesDispatchOutboxEntity>
        implements PlnApsDispatchService {

    private final PlnApsCaseService caseService;
    private final PlnSchedulingTaskDetailMapper taskDetailMapper;
    private final PlnSchedulingOperationMapper operationMapper;
    private final PlnSchedulingBatchAllocationMapper batchAllocationMapper;
    private final PlnIssueMapper issueMapper;
    private final PlnFactoryPlanningAuthorityService authorityService;
    private final PlnFormalPlanContractService formalPlanContractService;
    private final ObjectMapper objectMapper;

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static Long parseId(String value, String label) {
        try {
            Long id = Long.valueOf(value);
            require(id > 0, label + "必须为正整数");
            return id;
        } catch (RuntimeException ex) {
            if (ex instanceof CheckedException checked) throw checked;
            throw new CheckedException(label + "格式不正确");
        }
    }

    private static boolean isFingerprint(String value) {
        return value != null && value.matches("[0-9a-f]{64}");
    }

    private static String text(Long value) {
        return value == null ? null : value.toString();
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new CheckedException(message);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PlnApsMesDispatchDTO.DispatchView enqueue(Long caseId, Long selectedTaskId,
                                                     String publicationFingerprint) {
        require(caseId != null && selectedTaskId != null && isFingerprint(publicationFingerprint),
                "MES下达入账缺少案件、候选或正式发布指纹");
        PlnApsCaseDTO apsCase = caseService.detail(caseId);
        require("PUBLISHED".equals(apsCase.getCaseStatus())
                        && Objects.equals(apsCase.getSelectedTaskId(), selectedTaskId.toString())
                        && parseId(apsCase.getScenarioId(), "情景主键") > 0,
                "只有完成A3发布且候选一致的APS案件可以下达MES");
        MdmFactoryPlanningPolicyDTO policy = authorityService.requireCurrentPolicy(apsCase.getFactoryCode());
        Long frozenPolicyId = parseId(apsCase.getPlanningPolicyId(), "发布案件的计划权威策略主键");
        require(frozenPolicyId.equals(parseId(policy.getId(), "当前工厂的计划权威策略主键"))
                        && Objects.equals(apsCase.getPlanningPolicyVersion(), policy.getVersionNo())
                        && Objects.equals(apsCase.getPlanningPolicyFingerprint(), policy.getContentFingerprint())
                        && Objects.equals(apsCase.getMrpAuthority(), policy.getMrpAuthority()),
                "A3发布后工厂计划权威已变化，禁止按旧策略下达MES");
        PlnFormalPlanContractDTO formalContract = formalPlanContractService.getVerifiedContract(
                apsCase.getFormalPlanContractNo(), apsCase.getFormalPlanContractVersion());
        require(Objects.equals(formalContract.getSourceContentFingerprint(),
                        apsCase.getFormalPlanContractFingerprint())
                        && Objects.equals(formalContract.getPlanningPolicyId(), policy.getId()),
                "A3发布冻结的正式计划合同已失效或与当前策略不一致");
        authorityService.revalidate(policy);
        Long tenantId = TenantContextHolder.getTenantId();
        require(tenantId != null && tenantId > 0, "MES下达缺少租户上下文");
        baseMapper.lock("APS_MES_OUTBOX:" + tenantId + ':' + apsCase.getFactoryCode() + ':'
                + caseId + ':' + publicationFingerprint);
        PlnApsMesDispatchOutboxEntity existing = baseMapper.selectOne(
                new LambdaQueryWrapper<PlnApsMesDispatchOutboxEntity>()
                        .eq(PlnApsMesDispatchOutboxEntity::getTenantId, tenantId)
                        .eq(PlnApsMesDispatchOutboxEntity::getFactoryCode, apsCase.getFactoryCode())
                        .eq(PlnApsMesDispatchOutboxEntity::getCaseId, caseId)
                        .eq(PlnApsMesDispatchOutboxEntity::getPublicationFingerprint, publicationFingerprint)
                        .last("LIMIT 1"));
        if (existing != null) {
            caseService.recordDispatchStatus(caseId, caseDispatchStatus(existing.getStatus()),
                    "APS-MES-RECOVER:" + existing.getId() + ':' + existing.getStatus(),
                    "复用既有MES下达Outbox并同步案件汇总状态：" + existing.getStatus());
            return toView(existing);
        }

        var sources = releaseRows(tenantId, apsCase.getFactoryCode(), selectedTaskId);
        var details = sources.details();
        require(!details.isEmpty(), "已发布APS候选没有可下达的生产计划");
        var operations = sources.operations();
        var allocations = sources.allocations();
        var sourceIssues = sources.issues();
        require(sourceIssues.size() == details.stream().map(PlnSchedulingTaskDetailEntity::getIssueId).distinct().count(),
                "已发布APS候选的来源生产计划不完整");
        List<List<Long>> groups = dispatchGroups(details, allocations);
        List<PlnApsMesDispatchDTO.PlanItem> items = new ArrayList<>();
        for (List<Long> issueIds : groups) {
            List<PlnSchedulingTaskDetailEntity> groupDetails = details.stream()
                    .filter(detail -> issueIds.contains(detail.getIssueId())).toList();
            List<PlnSchedulingOperationEntity> issueOperations = operations.stream()
                    .filter(row -> issueIds.contains(row.getIssueId())).toList();
            List<PlnIssueEntity> groupIssues = sourceIssues.stream()
                    .filter(row -> issueIds.contains(row.getId())).sorted(java.util.Comparator.comparing(PlnIssueEntity::getId))
                    .toList();
            List<PlnSchedulingBatchAllocationEntity> groupAllocations = allocations.stream()
                    .filter(row -> issueIds.contains(row.getIssueId())).toList();
            require(groupDetails.size() == issueIds.size() && groupDetails.stream().allMatch(detail -> Boolean.TRUE.equals(detail.getLockStatus()))
                            && groupIssues.size() == issueIds.size() && !issueOperations.isEmpty()
                            && issueOperations.stream().allMatch(row -> Boolean.TRUE.equals(row.getLockStatus())
                            && !Boolean.TRUE.equals(row.getHardBlocked())),
                    "下达单元中的计划工序未完整锁定或存在硬阻断，禁止下达MES");
            List<PlnSchedulingOperationEntity> workshops = issueOperations.stream()
                    .filter(row -> "WORKSHOP".equals(row.getResourceType()) && StrUtil.isNotBlank(row.getResourceCode()))
                    .toList();
            // 工单车间会约束所有工序的可派工位。仅当整组冻结工序都明确锁在同一车间时采用。
            boolean commonWorkshop = workshops.size() == issueOperations.size()
                    && workshops.stream().map(PlnSchedulingOperationEntity::getResourceCode).distinct().count() == 1;
            String workshopCode = commonWorkshop ? workshops.get(0).getResourceCode() : null;
            String workshopName = workshopCode == null ? null : workshops.stream()
                    .filter(row -> Objects.equals(workshopCode, row.getResourceCode()))
                    .map(PlnSchedulingOperationEntity::getResourceName).filter(StrUtil::isNotBlank)
                    .findFirst().orElse(null);
            PlnSchedulingTaskDetailEntity primary = groupDetails.get(0);
            List<String> issueIdTexts = issueIds.stream().map(String::valueOf).toList();
            List<String> issueNos = groupDetails.stream().map(PlnSchedulingTaskDetailEntity::getIssueNo).toList();
            items.add(new PlnApsMesDispatchDTO.PlanItem().setDispatchKey(String.join(",", issueIdTexts))
                    .setIssueId(text(primary.getIssueId())).setIssueNo(primary.getIssueNo())
                    .setIssueIds(issueIdTexts).setIssueNos(issueNos).setProductCode(primary.getProductCode())
                    .setProductName(primary.getProductName()).setWorkshopCode(workshopCode)
                    .setWorkshopName(workshopName).setOperationCount(issueOperations.size())
                    .setDispatchEvidenceFingerprint(dispatchEvidence(
                            groupIssues, groupDetails, issueOperations, groupAllocations))
                    .setOperationEvidenceFingerprint(sha256(json(issueOperations)))
                    .setPlannedSources(freezeSources(groupDetails, groupIssues, groupAllocations)));
        }
        String requestId = "APS-MES-" + caseId + '-' + publicationFingerprint.substring(0, 16);
        PlnApsMesDispatchDTO.Envelope envelope = new PlnApsMesDispatchDTO.Envelope()
                .setContractVersion("PLAN_APS_MES_DISPATCH_V1").setRequestId(requestId)
                .setCaseId(caseId.toString()).setScenarioId(apsCase.getScenarioId())
                .setSelectedTaskId(selectedTaskId.toString()).setPublicationFingerprint(publicationFingerprint)
                .setFactoryCode(apsCase.getFactoryCode()).setMrpAuthority(apsCase.getMrpAuthority())
                .setPlanningPolicyId(policy.getId()).setPlanningPolicyVersion(policy.getVersionNo())
                .setPlanningPolicyFingerprint(policy.getContentFingerprint())
                .setProductionOrderSyncMode(policy.getProductionOrderSyncMode())
                .setFormalPlanContractNo(apsCase.getFormalPlanContractNo())
                .setFormalPlanContractVersion(apsCase.getFormalPlanContractVersion())
                .setFormalPlanContractFingerprint(apsCase.getFormalPlanContractFingerprint())
                .setItems(List.copyOf(items));
        String payload = json(envelope);
        String requestFingerprint = sha256(payload);
        String operator = SecurityUtils.getUser().getUsername();
        PlnApsMesDispatchOutboxEntity row = new PlnApsMesDispatchOutboxEntity()
                .setCaseId(caseId).setScenarioId(parseId(apsCase.getScenarioId(), "情景主键"))
                .setSelectedTaskId(selectedTaskId).setPublicationFingerprint(publicationFingerprint)
                .setRequestId(requestId).setRequestFingerprint(requestFingerprint).setPayloadJson(payload)
                .setStatus("PENDING").setAttemptCount(0).setDispatchedCount(0).setFailedCount(items.size())
                .setQueuedTime(LocalDateTime.now()).setFactoryCode(apsCase.getFactoryCode());
        row.setId(IdUtil.getSnowflakeNextId());
        row.setTenantId(tenantId);
        row.setCreateBy(operator);
        require(baseMapper.insert(row) == 1, "MES下达Outbox入账失败");
        caseService.recordDispatchStatus(caseId, "PENDING", "APS-MES-QUEUE:" + row.getId(),
                "A3正式发布结果已写入MES事务Outbox，等待异步下达");
        return toView(row);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PlnApsMesDispatchDTO.DispatchView detail(Long caseId) {
        var origin = caseService.findCurrentDispatchOrigin(caseId);
        return originalView(originalRow(origin, false), origin);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PlnApsMesDispatchDTO.OriginalDispatch readOriginal(String publishRequestId, Long outboxId) {
        var origin = caseService.findDispatchOrigin(publishRequestId, outboxId);
        var view = originalView(originalRow(origin, false), origin);
        return new PlnApsMesDispatchDTO.OriginalDispatch(origin, view);
    }

    /** 原发布审批已消费时才读取原计划数量。回执正常但数量原件缺失时可继续查询原单。 */
    private PlnApsMesDispatchDTO.DispatchView originalView(
            PlnApsMesDispatchOutboxEntity row, PlnApsMesDispatchDTO.Origin origin) {
        var view = toView(row).setPublishRequestId(origin.publishRequestId());
        if (StrUtil.isNotBlank(origin.publishRequestId())) {
            view.setPlannedSources(originalPlannedSources(row));
        }
        return view;
    }

    /** 源范围通过原下达行的租户、工厂和候选主键一次性读取。 */
    private ReleaseRows releaseRows(Long tenant, String factory, Long selectedTaskId) {
        var details = taskDetailMapper.selectList(new LambdaQueryWrapper<PlnSchedulingTaskDetailEntity>()
                .eq(PlnSchedulingTaskDetailEntity::getTenantId, tenant)
                .eq(PlnSchedulingTaskDetailEntity::getFactoryCode, factory)
                .eq(PlnSchedulingTaskDetailEntity::getTaskId, selectedTaskId)
                .orderByAsc(PlnSchedulingTaskDetailEntity::getIssueId));
        if (details.isEmpty()) {
            return new ReleaseRows(List.of(), List.of(), List.of(), List.of());
        }
        var operations = operationMapper.selectList(new LambdaQueryWrapper<PlnSchedulingOperationEntity>()
                .eq(PlnSchedulingOperationEntity::getTenantId, tenant)
                .eq(PlnSchedulingOperationEntity::getFactoryCode, factory)
                .eq(PlnSchedulingOperationEntity::getTaskId, selectedTaskId)
                .orderByAsc(PlnSchedulingOperationEntity::getIssueId)
                .orderByAsc(PlnSchedulingOperationEntity::getOperationSeq)
                .orderByAsc(PlnSchedulingOperationEntity::getId));
        var allocations = batchAllocationMapper.selectList(new LambdaQueryWrapper<PlnSchedulingBatchAllocationEntity>()
                .eq(PlnSchedulingBatchAllocationEntity::getTenantId, tenant)
                .eq(PlnSchedulingBatchAllocationEntity::getFactoryCode, factory)
                .eq(PlnSchedulingBatchAllocationEntity::getTaskId, selectedTaskId)
                .orderByAsc(PlnSchedulingBatchAllocationEntity::getBatchId)
                .orderByAsc(PlnSchedulingBatchAllocationEntity::getAllocationSeq));
        var issues = issueMapper.selectList(new LambdaQueryWrapper<PlnIssueEntity>()
                .eq(PlnIssueEntity::getTenantId, tenant)
                .eq(PlnIssueEntity::getFactoryCode, factory)
                .in(PlnIssueEntity::getId, details.stream().map(PlnSchedulingTaskDetailEntity::getIssueId).distinct().toList())
                .orderByAsc(PlnIssueEntity::getId));
        return new ReleaseRows(details, operations, allocations, issues);
    }

    /**
     * 数量来自已锁定的原计划明细。拆合批核对同一计划的分配合计，普通无批次来源核原计划数量。
     * 数量证据不足时省略比例依据，原下达单仍可按既有规则办理。
     */
    private List<PlannedSource> freezeSources(List<PlnSchedulingTaskDetailEntity> details, List<PlnIssueEntity> issues,
                                              List<PlnSchedulingBatchAllocationEntity> allocations) {
        if (details.isEmpty() || details.size() != issues.size()) {
            return null;
        }
        Map<Long, PlnIssueEntity> originalIssues = new HashMap<>();
        for (var issue : issues) {
            if (issue.getId() == null || originalIssues.putIfAbsent(issue.getId(), issue) != null) {
                return null;
            }
        }
        Map<Long, BigDecimal> allocatedByIssue = new HashMap<>();
        Set<List<String>> allocationSlots = new HashSet<>();
        for (var allocation : allocations) {
            var issue = originalIssues.get(allocation.getIssueId());
            if (issue == null || allocation.getBatchId() == null || StrUtil.isBlank(allocation.getBatchNo())
                    || allocation.getAllocationSeq() == null || allocation.getAllocationSeq() <= 0
                    || !allocationSlots.add(List.of(allocation.getBatchId().toString(), allocation.getAllocationSeq().toString()))
                    || !Objects.equals(issue.getIssueNo(), allocation.getIssueNo())
                    || !Objects.equals(issue.getProductCode(), allocation.getProductCode())
                    || !sameQuantity(issue.getNum(), allocation.getIssueQuantitySnapshot())
                    || allocation.getAllocatedQuantity() == null || allocation.getAllocatedQuantity().signum() <= 0) {
                return null;
            }
            allocatedByIssue.merge(allocation.getIssueId(), allocation.getAllocatedQuantity(), BigDecimal::add);
        }
        var result = new ArrayList<PlannedSource>();
        for (var detail : details) {
            var issue = originalIssues.remove(detail.getIssueId());
            if (issue == null || !Boolean.TRUE.equals(detail.getLockStatus())
                    || !Objects.equals(issue.getIssueNo(), detail.getIssueNo())
                    || !Objects.equals(issue.getProductCode(), detail.getProductCode())
                    || !sameQuantity(issue.getNum(), detail.getNum())
                    || (!allocations.isEmpty() && !sameQuantity(detail.getNum(), allocatedByIssue.get(detail.getIssueId())))) {
                return null;
            }
            result.add(new PlannedSource(text(detail.getIssueId()), detail.getIssueNo(), detail.getProductCode(),
                    detail.getNum().stripTrailingZeros().toPlainString()));
        }
        return List.copyOf(result);
    }

    private static boolean sameQuantity(BigDecimal expected, BigDecimal actual) {
        return expected != null && expected.signum() > 0 && actual != null && expected.compareTo(actual) == 0;
    }

    /** 同时核不可变载荷指纹、原单身份以及不重复的全部下达单元，缺项不展示跨单合计。 */
    private List<PlannedSource> originalPlannedSources(PlnApsMesDispatchOutboxEntity row) {
        var envelope = readReleaseEnvelope(row);
        if (envelope == null) {
            return null;
        }
        var items = envelope.getItems();
        var seenIssues = new HashSet<String>();
        var result = new ArrayList<PlannedSource>();
        int frozenItemCount = 0;
        for (var item : items) {
            if (!validItem(item, seenIssues)) {
                return null;
            }
            if (item.getPlannedSources() == null) {
                continue;
            }
            frozenItemCount++;
            if (!matchesItem(item, item.getPlannedSources())) {
                return null;
            }
            result.addAll(item.getPlannedSources());
        }
        if (frozenItemCount == items.size()) {
            return List.copyOf(result);
        }
        return frozenItemCount == 0 ? recoverReleaseSources(row, items) : null;
    }

    private PlnApsMesDispatchDTO.Envelope readReleaseEnvelope(PlnApsMesDispatchOutboxEntity row) {
        String raw = row.getPayloadJson();
        if (raw == null || !Objects.equals(sha256(raw), row.getRequestFingerprint())) {
            return null;
        }
        Integer dispatched = row.getDispatchedCount();
        Integer failed = row.getFailedCount();
        if (dispatched == null || failed == null || dispatched < 0 || failed < 0) {
            return null;
        }
        try {
            PlnApsMesDispatchDTO.Envelope envelope = objectMapper.readerFor(PlnApsMesDispatchDTO.Envelope.class)
                    .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION).readValue(raw);
            return envelope != null && "PLAN_APS_MES_DISPATCH_V1".equals(envelope.getContractVersion())
                    && Objects.equals(row.getRequestId(), envelope.getRequestId())
                    && Objects.equals(row.getFactoryCode(), envelope.getFactoryCode())
                    && Objects.equals(text(row.getCaseId()), envelope.getCaseId())
                    && Objects.equals(text(row.getScenarioId()), envelope.getScenarioId())
                    && Objects.equals(text(row.getSelectedTaskId()), envelope.getSelectedTaskId())
                    && isFingerprint(envelope.getPublicationFingerprint())
                    && Objects.equals(row.getPublicationFingerprint(), envelope.getPublicationFingerprint())
                    && envelope.getItems() != null && !envelope.getItems().isEmpty()
                    && envelope.getItems().size() == (long) dispatched + failed ? envelope : null;
        } catch (IOException invalid) {
            return null;
        }
    }

    private static boolean validItem(PlnApsMesDispatchDTO.PlanItem item, Set<String> knownIssues) {
        if (item == null || item.getIssueIds() == null || item.getIssueIds().isEmpty()
                || item.getIssueNos() == null || item.getIssueNos().size() != item.getIssueIds().size()
                || !Objects.equals(item.getIssueIds().get(0), item.getIssueId())
                || !Objects.equals(item.getIssueNos().get(0), item.getIssueNo())
                || StrUtil.isBlank(item.getProductCode()) || item.getOperationCount() == null || item.getOperationCount() <= 0
                || !isFingerprint(item.getDispatchEvidenceFingerprint()) || !isFingerprint(item.getOperationEvidenceFingerprint())) {
            return false;
        }
        for (int index = 0; index < item.getIssueIds().size(); index++) {
            String id = item.getIssueIds().get(index);
            if (id == null || !id.matches("[1-9][0-9]{0,18}") || !knownIssues.add(id)
                    || StrUtil.isBlank(item.getIssueNos().get(index))) {
                return false;
            }
        }
        return Objects.equals(item.getDispatchKey(), String.join(",", item.getIssueIds()));
    }

    private static boolean matchesItem(PlnApsMesDispatchDTO.PlanItem item, List<PlannedSource> sources) {
        if (sources == null || sources.size() != item.getIssueIds().size()) {
            return false;
        }
        for (int index = 0; index < sources.size(); index++) {
            var source = sources.get(index);
            if (source == null || !Objects.equals(source.issueId(), item.getIssueIds().get(index))
                    || !Objects.equals(source.issueNo(), item.getIssueNos().get(index))
                    || !Objects.equals(source.productCode(), item.getProductCode())
                    || source.quantity() == null || !source.quantity().matches("[0-9]+(?:\\.[0-9]+)?")
                    || new BigDecimal(source.quantity()).signum() <= 0) {
                return false;
            }
        }
        return true;
    }

    /** 仅从仍能逐单元重算两个原冻结指纹的历史发布补读数量，不更新历史载荷。 */
    private List<PlannedSource> recoverReleaseSources(PlnApsMesDispatchOutboxEntity row,
                                                      List<PlnApsMesDispatchDTO.PlanItem> items) {
        var rows = releaseRows(row.getTenantId(), row.getFactoryCode(), row.getSelectedTaskId());
        if (rows.details().isEmpty() || rows.details().stream().anyMatch(detail -> detail.getIssueId() == null)
                || rows.allocations().stream().anyMatch(allocation -> allocation.getIssueId() == null || allocation.getBatchId() == null)) {
            return null;
        }
        var groups = dispatchGroups(rows.details(), rows.allocations()).stream()
                .map(group -> group.stream().map(String::valueOf).toList()).toList();
        if (!groups.equals(items.stream().map(PlnApsMesDispatchDTO.PlanItem::getIssueIds).toList())) {
            return null;
        }
        var result = new ArrayList<PlannedSource>();
        for (var item : items) {
            var ids = new HashSet<>(item.getIssueIds());
            var details = rows.details().stream().filter(detail -> ids.contains(text(detail.getIssueId()))).toList();
            var operations = rows.operations().stream().filter(operation -> ids.contains(text(operation.getIssueId()))).toList();
            var issues = rows.issues().stream().filter(issue -> ids.contains(text(issue.getId()))).toList();
            var allocations = rows.allocations().stream().filter(allocation -> ids.contains(text(allocation.getIssueId()))).toList();
            if (operations.size() != item.getOperationCount()
                    || !item.getOperationEvidenceFingerprint().equals(sha256(json(operations)))
                    || !item.getDispatchEvidenceFingerprint().equals(dispatchEvidence(issues, details, operations, allocations))) {
                return null;
            }
            var plannedSources = freezeSources(details, issues, allocations);
            if (!matchesItem(item, plannedSources)) {
                return null;
            }
            result.addAll(plannedSources);
        }
        return List.copyOf(result);
    }

    /** 一次读取所选候选中的原计划、锁定工序及拆合批来源。 */
    private record ReleaseRows(List<PlnSchedulingTaskDetailEntity> details,
                               List<PlnSchedulingOperationEntity> operations,
                               List<PlnSchedulingBatchAllocationEntity> allocations,
                               List<PlnIssueEntity> issues) {}

    /** 与来源查询共用事务快照；人工重试还需持有原下达单行锁，避免与发送工作器并发改写。 */
    private PlnApsMesDispatchOutboxEntity originalRow(PlnApsMesDispatchDTO.Origin origin, boolean lock) {
        var query = new LambdaQueryWrapper<PlnApsMesDispatchOutboxEntity>()
                .eq(PlnApsMesDispatchOutboxEntity::getId, Long.valueOf(origin.outboxId()))
                .eq(PlnApsMesDispatchOutboxEntity::getCaseId, Long.valueOf(origin.caseId()))
                .eq(PlnApsMesDispatchOutboxEntity::getTenantId, Long.valueOf(origin.tenantId()))
                .eq(PlnApsMesDispatchOutboxEntity::getFactoryCode, origin.factoryCode())
                .eq(PlnApsMesDispatchOutboxEntity::getDelFlag, "0");
        if (lock) {
            query.last("FOR UPDATE");
        }
        var row = baseMapper.selectOne(query);
        require(row != null, "已核实的下达原单无法读取，请刷新核对");
        return row;
    }

    /** 原接口按案件办理，仅在真实下达记录唯一时兼容旧客户端。 */
    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.REPEATABLE_READ)
    public PlnApsMesDispatchDTO.DispatchView retry(Long caseId, String reason) {
        var origin = caseService.findCurrentDispatchOrigin(caseId);
        boolean hasOtherDispatch = baseMapper.exists(new LambdaQueryWrapper<PlnApsMesDispatchOutboxEntity>()
                .eq(PlnApsMesDispatchOutboxEntity::getCaseId, caseId)
                .eq(PlnApsMesDispatchOutboxEntity::getTenantId, Long.valueOf(origin.tenantId()))
                .eq(PlnApsMesDispatchOutboxEntity::getFactoryCode, origin.factoryCode())
                .eq(PlnApsMesDispatchOutboxEntity::getDelFlag, "0")
                .ne(PlnApsMesDispatchOutboxEntity::getId, Long.valueOf(origin.outboxId())));
        require(!hasOtherDispatch, "该案件存在多次下达，请在执行跟踪中确认具体下达单");
        return requeue(originalRow(origin, true), reason).setPublishRequestId(origin.publishRequestId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.REPEATABLE_READ)
    public PlnApsMesDispatchDTO.DispatchView retryConfirmed(Long caseId, Long outboxId,
            PlnApsMesDispatchDTO.ConfirmedRetryCommand command) {
        var origin = caseService.findCurrentDispatchOrigin(caseId);
        require(command != null && Objects.equals(origin.outboxId(), text(outboxId)),
                "当前下达单与已确认的原单不一致，请刷新后重新核对");
        var row = originalRow(origin, true);
        require(StrUtil.isNotBlank(command.getRequestId())
                        && Objects.equals(row.getRequestId(), command.getRequestId()),
                "当前下达单与已确认的原单不一致，请刷新后重新核对");
        require(command.getAttemptCount() != null
                        && Objects.equals(row.getAttemptCount(), command.getAttemptCount())
                        && Objects.equals(row.getStatus(), command.getStatus()),
                "MES下达状态或发送轮次已变化，请核对最新回执");
        return requeue(row, command.getReason()).setPublishRequestId(origin.publishRequestId());
    }

    /** 原单已锁定，重新入队保留所有逐项回执，工作器只续办未成功的单元。 */
    private PlnApsMesDispatchDTO.DispatchView requeue(PlnApsMesDispatchOutboxEntity row, String reason) {
        require(StrUtil.isNotBlank(reason) && reason.trim().length() <= 500,
                "MES下达重试原因不能为空且不能超过500个字符");
        require(List.of("PARTIAL", "RETRY_WAIT", "MANUAL_REVIEW", "DEAD_LETTER").contains(row.getStatus()),
                "当前MES下达状态不允许人工重试");
        row.setStatus("PENDING").setNextRetryTime(LocalDateTime.now()).setLeaseToken(null).setLeaseUntil(null)
                .setLastError("人工重试：" + reason.trim()).setUpdateBy(SecurityUtils.getUser().getUsername());
        require(baseMapper.updateById(row) == 1, "MES下达重试入队失败");
        caseService.recordDispatchStatus(row.getCaseId(), "DISPATCHING",
                "APS-MES-REQUEUE:" + row.getId() + ':' + (Objects.requireNonNullElse(row.getAttemptCount(), 0) + 1),
                "有权限人员确认后重新排队MES下达：" + reason.trim());
        return toView(row);
    }

    @Override
    public void verifyFrozenItem(Long selectedTaskId, PlnApsMesDispatchDTO.PlanItem item) {
        require(selectedTaskId != null && selectedTaskId > 0 && item != null
                        && isFingerprint(item.getDispatchEvidenceFingerprint())
                        && item.getIssueIds() != null && !item.getIssueIds().isEmpty(),
                "MES下达单元缺少发布证据");
        List<Long> issueIds = item.getIssueIds().stream().map(value -> parseId(value, "生产计划主键"))
                .distinct().sorted().toList();
        String factoryCode = com.kitex.common.data.orgFilter.FactoryContextHolder.getFactoryCode();
        require(StrUtil.isNotBlank(factoryCode), "MES下达证据复核缺少工厂上下文");
        // 下达稍后还需写回这些计划，按主键顺序直接持写锁，避免两个发送者同时升级共享锁。
        List<PlnIssueEntity> sourceIssues = issueMapper.selectList(new LambdaQueryWrapper<PlnIssueEntity>()
                .in(PlnIssueEntity::getId, issueIds).eq(PlnIssueEntity::getFactoryCode, factoryCode)
                .orderByAsc(PlnIssueEntity::getId).last("FOR UPDATE"));
        List<PlnSchedulingTaskDetailEntity> details = taskDetailMapper.selectList(
                new LambdaQueryWrapper<PlnSchedulingTaskDetailEntity>()
                        .eq(PlnSchedulingTaskDetailEntity::getTaskId, selectedTaskId)
                        .in(PlnSchedulingTaskDetailEntity::getIssueId, issueIds)
                        .eq(PlnSchedulingTaskDetailEntity::getFactoryCode, factoryCode)
                        .orderByAsc(PlnSchedulingTaskDetailEntity::getIssueId).last("FOR SHARE"));
        List<PlnSchedulingOperationEntity> operations = operationMapper.selectList(
                new LambdaQueryWrapper<PlnSchedulingOperationEntity>()
                        .eq(PlnSchedulingOperationEntity::getTaskId, selectedTaskId)
                        .in(PlnSchedulingOperationEntity::getIssueId, issueIds)
                        .eq(PlnSchedulingOperationEntity::getFactoryCode, factoryCode)
                        .orderByAsc(PlnSchedulingOperationEntity::getIssueId)
                        .orderByAsc(PlnSchedulingOperationEntity::getOperationSeq)
                        .orderByAsc(PlnSchedulingOperationEntity::getId).last("FOR SHARE"));
        List<PlnSchedulingBatchAllocationEntity> allocations = batchAllocationMapper.selectList(
                new LambdaQueryWrapper<PlnSchedulingBatchAllocationEntity>()
                        .eq(PlnSchedulingBatchAllocationEntity::getTaskId, selectedTaskId)
                        .in(PlnSchedulingBatchAllocationEntity::getIssueId, issueIds)
                        .eq(PlnSchedulingBatchAllocationEntity::getFactoryCode, factoryCode)
                        .orderByAsc(PlnSchedulingBatchAllocationEntity::getBatchId)
                        .orderByAsc(PlnSchedulingBatchAllocationEntity::getAllocationSeq).last("FOR SHARE"));
        require(sourceIssues.size() == issueIds.size() && details.size() == issueIds.size()
                        && operations.size() == item.getOperationCount()
                        && operations.stream().allMatch(row -> Boolean.TRUE.equals(row.getLockStatus())
                        && !Boolean.TRUE.equals(row.getHardBlocked()))
                        && Objects.equals(dispatchEvidence(sourceIssues, details, operations, allocations),
                        item.getDispatchEvidenceFingerprint()),
                "APS发布后的计划、批次或工序证据已变化，禁止按旧Outbox下达MES");
        if (item.getPlannedSources() != null) {
            require(Objects.equals(item.getPlannedSources(), freezeSources(details, sourceIssues, allocations)),
                    "下达计划数量与原发布锁定来源不一致");
        }
    }

    @Override
    public List<PlnApsMesDispatchDTO.ItemReceipt> readReceipts(PlnApsMesDispatchOutboxEntity row) {
        String snapshot = row.getResponseSnapshot();
        String fingerprint = row.getResponseFingerprint();
        if (snapshot == null) {
            require(fingerprint == null && Objects.equals(row.getDispatchedCount(), 0),
                    "MES下达逐项回执缺失，请核对原单的成功记录");
            return List.of();
        }
        // 有已保存指纹时必须逐字核对。历史无指纹记录仍按原回执及成功数校验。
        require(fingerprint == null || Objects.equals(fingerprint, sha256(snapshot)),
                "MES下达回执与落账指纹不一致，请核对原始回执");
        List<PlnApsMesDispatchDTO.ItemReceipt> receipts;
        try {
            receipts = objectMapper.readValue(snapshot, new TypeReference<>() {});
        } catch (java.io.IOException ex) {
            throw new CheckedException("MES下达逐项回执无法读取，请核对原始记录");
        }
        require(receipts != null, "MES下达回执清单缺失");
        Set<String> keys = new HashSet<>();
        int succeeded = 0;
        for (var receipt : receipts) {
            require(receipt != null && StrUtil.isNotBlank(receipt.getDispatchKey())
                            && keys.add(receipt.getDispatchKey()) && StrUtil.isNotBlank(receipt.getStatus()),
                    "MES下达回执缺少单元、状态或重复登记，请核对原单");
            if ("SUCCEEDED".equals(receipt.getStatus())) {
                succeeded++;
            }
        }
        require(Objects.equals(row.getDispatchedCount(), succeeded), "MES下达已确认数量与逐项回执不一致");
        return receipts;
    }

    private PlnApsMesDispatchDTO.DispatchView toView(PlnApsMesDispatchOutboxEntity row) {
        var receipts = readReceipts(row);
        receipts.forEach(item -> item.setTotalAcceptedQuantity(confirmedOrderQuantity(item)));
        return new PlnApsMesDispatchDTO.DispatchView().setOutboxId(text(row.getId()))
                .setCaseId(text(row.getCaseId())).setScenarioId(text(row.getScenarioId()))
                .setSelectedTaskId(text(row.getSelectedTaskId())).setRequestId(row.getRequestId())
                .setRequestFingerprint(row.getRequestFingerprint()).setPublicationFingerprint(row.getPublicationFingerprint())
                .setStatus(row.getStatus()).setAttemptCount(row.getAttemptCount())
                .setDispatchedCount(row.getDispatchedCount()).setFailedCount(row.getFailedCount())
                .setNextRetryTime(row.getNextRetryTime()).setLastError(row.getLastError()).setReceipts(receipts)
                .setQueuedTime(row.getQueuedTime()).setSentTime(row.getSentTime()).setCompletedTime(row.getCompletedTime());
    }

    /** 同一下达单元的工单按产品单位累加。旧回执缺少明细或重复引用同一原件时，总量待核。 */
    private String confirmedOrderQuantity(PlnApsMesDispatchDTO.ItemReceipt item) {
        var orders = item.getMesOrders();
        if (!"SUCCEEDED".equals(item.getStatus()) || orders == null || orders.isEmpty()) {
            return null;
        }
        Set<String> taskIds = new HashSet<>();
        Set<String> requestIds = new HashSet<>();
        BigDecimal total = BigDecimal.ZERO;
        for (var order : orders) {
            if (order == null || StrUtil.isBlank(order.getTaskId()) || StrUtil.isBlank(order.getRequestId())
                    || !taskIds.add(order.getTaskId()) || !requestIds.add(order.getRequestId())
                    || order.getAcceptedQuantity() == null || !order.getAcceptedQuantity().matches("[0-9]+(?:\\.[0-9]+)?")) {
                return null;
            }
            BigDecimal quantity = new BigDecimal(order.getAcceptedQuantity());
            if (quantity.signum() <= 0) {
                return null;
            }
            total = total.add(quantity);
        }
        return total.stripTrailingZeros().toPlainString();
    }

    /**
     * 同一合批中的来源计划必须作为不可分割单元下达；拆批或跨批关联通过集合传递闭包合并。
     * 没有批次账的历史计划保持逐计划下达。
     */
    private List<List<Long>> dispatchGroups(List<PlnSchedulingTaskDetailEntity> details,
                                            List<PlnSchedulingBatchAllocationEntity> allocations) {
        List<java.util.Set<Long>> sets = new ArrayList<>();
        allocations.stream().collect(java.util.stream.Collectors.groupingBy(
                        PlnSchedulingBatchAllocationEntity::getBatchId, java.util.LinkedHashMap::new,
                        java.util.stream.Collectors.mapping(PlnSchedulingBatchAllocationEntity::getIssueId,
                                java.util.stream.Collectors.toCollection(java.util.LinkedHashSet::new))))
                .values().forEach(set -> sets.add(new java.util.LinkedHashSet<>(set)));
        for (PlnSchedulingTaskDetailEntity detail : details) {
            if (sets.stream().noneMatch(set -> set.contains(detail.getIssueId()))) {
                sets.add(new java.util.LinkedHashSet<>(List.of(detail.getIssueId())));
            }
        }
        boolean merged;
        do {
            merged = false;
            outer:
            for (int left = 0; left < sets.size(); left++) {
                for (int right = left + 1; right < sets.size(); right++) {
                    if (sets.get(left).stream().anyMatch(sets.get(right)::contains)) {
                        sets.get(left).addAll(sets.remove(right));
                        merged = true;
                        break outer;
                    }
                }
            }
        } while (merged);
        return sets.stream().map(set -> set.stream().sorted().toList())
                .sorted(java.util.Comparator.comparing(group -> group.get(0))).toList();
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new CheckedException("生成MES下达不可变载荷失败", ex);
        }
    }

    private String dispatchEvidence(List<PlnIssueEntity> sourceIssues,
                                    List<PlnSchedulingTaskDetailEntity> details,
                                    List<PlnSchedulingOperationEntity> operations,
                                    List<PlnSchedulingBatchAllocationEntity> allocations) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("sourceIssues", sourceIssues.stream().map(this::issueEvidence).toList());
        evidence.put("taskDetails", details);
        evidence.put("operations", operations);
        evidence.put("batchAllocations", allocations);
        return sha256(json(evidence));
    }

    /**
     * 冻结影响初始排程下达的业务字段，排除 MES 接收后必然变化的状态、回执和审计时间。
     * 这样工作器在“MES已接收、Outbox回执尚未落账”的崩溃窗口仍可用永久请求号取回原回执。
     */
    private Map<String, Object> issueEvidence(PlnIssueEntity issue) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("id", issue.getId());
        value.put("issueNo", issue.getIssueNo());
        value.put("sourceDemandNo", issue.getSourceDemandNo());
        value.put("sourceMrpId", issue.getSourceMrpId());
        value.put("planningSourceKey", issue.getPlanningSourceKey());
        value.put("mpsLineId", issue.getMpsLineId());
        value.put("productCode", issue.getProductCode());
        value.put("productName", issue.getProductName());
        value.put("specificationModel", issue.getSpecificationModel());
        value.put("materialAttribute", issue.getMaterialAttribute());
        value.put("quantity", issue.getNum());
        value.put("demandTime", issue.getDemandTime());
        value.put("scheduledDate", issue.getScheduledDate());
        value.put("scheduledEndDate", issue.getScheduledEndDate());
        value.put("lockStatus", issue.getLockStatus());
        value.put("lockTaskId", issue.getLockTaskId());
        value.put("engineeringReleaseId", issue.getEngineeringReleaseId());
        value.put("engineeringContentHash", issue.getEngineeringContentHash());
        value.put("engineeringVersionNo", issue.getEngineeringVersionNo());
        value.put("engineeringRouteId", issue.getEngineeringRouteId());
        value.put("engineeringRouteCode", issue.getEngineeringRouteCode());
        value.put("engineeringBomId", issue.getEngineeringBomId());
        value.put("engineeringBomVersion", issue.getEngineeringBomVersion());
        value.put("factoryCode", issue.getFactoryCode());
        return value;
    }

    private String caseDispatchStatus(String outboxStatus) {
        return switch (outboxStatus) {
            case "SUCCEEDED" -> "SUCCEEDED";
            case "PARTIAL" -> "PARTIAL";
            case "RETRY_WAIT" -> "RETRY_WAIT";
            case "MANUAL_REVIEW" -> "MANUAL_REVIEW";
            case "DEAD_LETTER" -> "FAILED";
            case "PENDING" -> "PENDING";
            default -> "DISPATCHING";
        };
    }
}
