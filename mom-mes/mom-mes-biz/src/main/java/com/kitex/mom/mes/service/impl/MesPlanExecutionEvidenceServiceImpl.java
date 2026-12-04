package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.dto.MesDispatchedOrderProgressDTO;
import com.kitex.mom.mes.dto.MesPlanExecutionEvidenceDTO;
import com.kitex.mom.mes.dto.MesPlanToolingExecution;
import com.kitex.mom.mes.dto.MesReportInboundLedger;
import com.kitex.mom.mes.dto.MesReportTravelerDTO;
import com.kitex.mom.mes.dto.MesReportSourceAssignmentDTO;
import com.kitex.mom.mes.dto.MesSourcePlanOrdersDTO;
import com.kitex.mom.mes.entity.MesApsBatchAllocationEntity;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.entity.MesToolingExecutionEntity;
import com.kitex.mom.mes.mapper.MesApsBatchAllocationMapper;
import com.kitex.mom.mes.mapper.MesDispatchHistoryMapper;
import com.kitex.mom.mes.mapper.MesOutsourceCustodyLedger;
import com.kitex.mom.mes.mapper.MesOutsourceResultEvidenceReader;
import com.kitex.mom.mes.mapper.MesProduceTaskMapper;
import com.kitex.mom.mes.mapper.MesTaskArrangeMapper;
import com.kitex.mom.mes.mapper.MesTaskMapper;
import com.kitex.mom.mes.mapper.MesTaskReportMapper;
import com.kitex.mom.mes.mapper.MesToolingExecutionMapper;
import com.kitex.mom.mes.service.MesPlanExecutionEvidenceService;
import com.kitex.mom.mes.service.MesReportSourceAssignmentService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * MPS桶到MES的直接/拆批/合批精确取证。
 *
 * <p>有APS分配时只采用来源分配账，核对整个物理工单分配守恒，绝不把物理合批总量
 * 复制到各个来源桶。缺失工单、数量、工序或时间都留缺口；该查询不修改生产状态。</p>
 */
@Service
@RequiredArgsConstructor
public class MesPlanExecutionEvidenceServiceImpl extends ServiceImpl<MesTaskMapper, MesTaskEntity>
        implements MesPlanExecutionEvidenceService {
    private static final Set<String> STATUSES = Set.of("WAIT", "UN_RECEIVE", "RECEIVE", "PRODUCT", "PAUSE", "FINISH", "CLOSE");
    private static final Set<String> TASK_STATUSES = Set.of("CREATE", "ISSUE", "DISPATCH", "PRODUCT", "FINISH", "CLOSE");
    private static final Set<String> MOVABLE = Set.of("WAIT", "UN_RECEIVE");
    private final MesActualFactoryAccessService factoryAccess;
    private final MesApsBatchAllocationMapper allocationMapper;
    private final MesProduceTaskMapper operationMapper;
    private final MesTaskArrangeMapper arrangeMapper;
    private final MesReportSourceAssignmentService reportSourceService;
    private final MesPlanProductionEventReader productionEventReader;
    private final MesTaskReportMapper reportMapper;
    private final MesReportInboundLedgerReader ledgerReader;
    private final MesDispatchHistoryMapper dispatchHistoryMapper;
    private final MesReportPackagingReader packagingReader;
    private final MesTravelerPassHistoryService travelerHistory;
    private final MesOutsourceCustodyLedger outsourceCustody;
    private final MesOutsourceResultEvidenceReader outsourceResults;

    private static final int FINAL_REPORT_PAGE_SIZE = 20;

    private final MesPieceReworkTooling pieceReworkTooling;
    private final MesToolingExecutionMapper toolingExecutions;
    private final MesPlanToolingChangeoverReader toolingChangeover;

    private static final int TOOLING_PAGE_SIZE = 6;

    private static final int SOURCE_ORDER_PAGE_SIZE = 20;

    /** {@inheritDoc} 工单身份和完整分配账在同一快照中核对。每页多读一个主键判断是否还有下一页。 */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public MesSourcePlanOrdersDTO.Page sourceOrders(Long issueId, String issueNo, String factoryCode, Long afterTaskId) {
        String factory = factoryAccess.require("read");
        Long tenant = TenantContextHolder.getTenantId();
        require(tenant != null && tenant > 0 && Objects.equals(factory, factoryCode)
                        && issueId != null && issueId > 0 && StrUtil.isNotBlank(issueNo)
                        && (afterTaskId == null || afterTaskId > 0),
                "请从当前工厂的生产计划详情读取关联工单");
        String directRequest = "PLAN_ISSUE:" + issueId;
        var ids = allocationMapper.findSourceOrderIds(tenant, factory, directRequest, issueId,
                afterTaskId == null ? 0L : afterTaskId, SOURCE_ORDER_PAGE_SIZE + 1);
        var page = ids.subList(0, Math.min(ids.size(), SOURCE_ORDER_PAGE_SIZE));
        List<MesSourcePlanOrdersDTO.Order> orders = new ArrayList<>();
        List<MesSourcePlanOrdersDTO.Gap> gaps = new ArrayList<>();
        if (!page.isEmpty()) {
            var tasks = baseMapper.selectList(new LambdaQueryWrapper<MesTaskEntity>()
                    .eq(MesTaskEntity::getTenantId, tenant).eq(MesTaskEntity::getFactoryCode, factory)
                    .in(MesTaskEntity::getId, page)).stream().collect(Collectors.toMap(MesTaskEntity::getId, task -> task));
            var allocations = allocationMapper.selectList(new LambdaQueryWrapper<MesApsBatchAllocationEntity>()
                    .eq(MesApsBatchAllocationEntity::getTenantId, tenant).eq(MesApsBatchAllocationEntity::getFactoryCode, factory)
                    .in(MesApsBatchAllocationEntity::getMesTaskId, page)).stream()
                    .collect(Collectors.groupingBy(MesApsBatchAllocationEntity::getMesTaskId));
            for (Long id : page) {
                var task = tasks.get(id);
                if (task == null) {
                    gaps.add(new MesSourcePlanOrdersDTO.Gap(id.toString(), "分配行所指工单缺失或已删除"));
                    continue;
                }
                try {
                    orders.add(sourceOrder(task, allocations.getOrDefault(id, List.of()), issueId, issueNo));
                } catch (CheckedException mismatch) {
                    // 只隔离这一行的归属冲突。数据库或权限错误仍由整页读取向上返回。
                    gaps.add(new MesSourcePlanOrdersDTO.Gap(id.toString(), mismatch.getMessage()));
                }
            }
        }
        String next = ids.size() > page.size() ? page.get(page.size() - 1).toString() : null;
        return new MesSourcePlanOrdersDTO.Page(tenant.toString(), factory, issueId.toString(), issueNo, orders, gaps, next);
    }

    /** 普通下达按原号独占工单。拆合批须先核全单守恒，再返回所选计划的份额。已关闭工单仍可回查。 */
    private MesSourcePlanOrdersDTO.Order sourceOrder(MesTaskEntity task, List<MesApsBatchAllocationEntity> rows,
            Long issueId, String issueNo) {
        String mismatch = "工单 " + task.getId() + " 与来源计划的接单或分配记录不一致，请核对原单";
        require(StrUtil.isNotBlank(task.getCode()) && StrUtil.isNotBlank(task.getSourceRequestFingerprint())
                        && task.getCreateTime() != null && positive(task.getNoticeNum()), mismatch);
        BigDecimal allocated;
        BigDecimal inboundNet;
        if (("PLAN_ISSUE:" + issueId).equals(task.getSourceRequestId())) {
            require(task.getApsBatchId() == null && StrUtil.isBlank(task.getApsBatchNo())
                    && rows.isEmpty() && issueNo.equals(task.getPlanNo()), mismatch);
            allocated = task.getNoticeNum();
            inboundNet = directInboundNet(task);
        } else {
            require(task.getApsBatchId() != null && task.getApsBatchId() > 0 && StrUtil.isNotBlank(task.getApsBatchNo())
                    && ("PLAN_APS_BATCH:" + task.getApsBatchId()).equals(task.getSourceRequestId()), mismatch);
            String gap = batchSourceGap(task, rows);
            if (gap != null) {
                throw new CheckedException(gap);
            }
            var source = rows.stream()
                    .filter(row -> issueId.equals(row.getIssueId()) && issueNo.equals(row.getIssueNo()))
                    .findFirst().orElseThrow(() -> new CheckedException(mismatch));
            allocated = source.getAllocatedQuantity();
            inboundNet = inboundSharesBalance(task, rows) ? source.getInStockQuantity() : null;
        }
        return new MesSourcePlanOrdersDTO.Order(task.getId().toString(), task.getCode(), task.getSourceRequestId(),
                task.getApsBatchNo(), time(task.getCreateTime()), decimal(task.getNoticeNum()), decimal(allocated),
                decimal(inboundNet));
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public MesDispatchedOrderProgressDTO.View orderProgress(MesDispatchedOrderProgressDTO.Query query) {
        String factory = factoryAccess.require("read");
        Long tenant = TenantContextHolder.getTenantId();
        var task = receivedOrder(query, tenant, factory);
        boolean batchOrder = task.getApsBatchId() != null;

        // 批量取证入口同时核工单编码在本组织唯一，防止同码工序串到另一张工单。
        var proof = reportSourceService.taskEvidenceBatch(List.of(task.getId())).get(task.getId());
        require(proof != null && Objects.equals(proof.getTenantId(), tenant.toString())
                        && Objects.equals(proof.getFactoryCode(), factory) && Objects.equals(proof.getTaskCode(), task.getCode())
                        && Objects.equals(proof.getTaskId(), task.getId().toString()),
                "末序报工证据与原工单身份不一致");
        List<MesProduceTaskEntity> operations = operationMapper.selectList(orderOperations(task)
                .orderByAsc(MesProduceTaskEntity::getRouteOrder).orderByAsc(MesProduceTaskEntity::getId));
        List<MesDispatchedOrderProgressDTO.Operation> rows = operations.stream().map(op ->
                new MesDispatchedOrderProgressDTO.Operation(op.getId().toString(), op.getCode(), op.getRouteOrder(),
                        op.getRouteCode(), op.getRouteName(), op.getSourceRouteNodeCode(), op.getStatus(),
                        decimal(op.getNoticeNum()), decimal(op.getCompleteNum()), decimal(op.getQualityReleasedNum())))
                .toList();
        List<String> gaps = new ArrayList<>(proof.getGaps());
        boolean complete = Boolean.TRUE.equals(proof.getSourceComplete());
        if (!complete && gaps.isEmpty()) {
            gaps.add("末序报工尚未全部核定到来源计划");
        }
        var allocations = allocationMapper.selectList(new LambdaQueryWrapper<MesApsBatchAllocationEntity>()
                .eq(MesApsBatchAllocationEntity::getTenantId, tenant).eq(MesApsBatchAllocationEntity::getFactoryCode, factory)
                .eq(MesApsBatchAllocationEntity::getMesTaskId, task.getId())
                .orderByAsc(MesApsBatchAllocationEntity::getAllocationSeq, MesApsBatchAllocationEntity::getId));
        var sources = orderSources(task, batchOrder, allocations, proof, gaps);
        return new MesDispatchedOrderProgressDTO.View(tenant.toString(), factory, task.getId().toString(),
                task.getCode(), task.getSourceRequestId(), task.getApsBatchNo(), task.getStatus(),
                proof.getLiveReportedQuantity(), decimal(task.getInStockNum()), decimal(task.getUnInStockNum()),
                time(LocalDateTime.now()), sources, rows, gaps);
    }

    /** {@inheritDoc} 所有派工、当前领用轮次及可见的换型归属在同一 MES 快照读取。 */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public MesPlanToolingExecution.Page orderTooling(MesPlanToolingExecution.Query query) {
        String factory = factoryAccess.require("read");
        require(query != null && query.operationId() != null && query.operationId() > 0
                        && StrUtil.isNotBlank(query.operationCode())
                        && (query.afterArrangeId() == null || query.afterArrangeId() > 0),
                "请从原工单回执选择工序和派工");
        Long tenant = TenantContextHolder.getTenantId();
        var task = receivedOrder(query.order(), tenant, factory);
        require(baseMapper.selectCount(new LambdaQueryWrapper<MesTaskEntity>()
                .eq(MesTaskEntity::getTenantId, tenant).eq(MesTaskEntity::getFactoryCode, factory)
                .eq(MesTaskEntity::getCode, task.getCode())) == 1, "当前工单编号不唯一，请核对 MES 原单");
        var nodes = operationMapper.selectList(orderOperations(task)
                .eq(MesProduceTaskEntity::getCode, query.operationCode()).last("LIMIT 2"));
        require(nodes.size() == 1, "原工序任务未找到或编号不唯一");
        var operation = nodes.get(0);
        var node = StrUtil.blankToDefault(operation.getSourceRouteNodeCode(), null);
        require(query.operationId().equals(operation.getId())
                        && Objects.equals(StrUtil.blankToDefault(query.routeNodeCode(), null), node),
                "实际工序主键或冻结路线节点与原回执不一致");

        var dispatches = arrangeMapper.selectList(new LambdaQueryWrapper<MesTaskArrangeEntity>()
                .eq(MesTaskArrangeEntity::getTenantId, tenant)
                .eq(MesTaskArrangeEntity::getFactoryCode, factory)
                .eq(MesTaskArrangeEntity::getTaskCode, task.getCode())
                .eq(MesTaskArrangeEntity::getProduceTaskCode, operation.getCode())
                .gt(query.afterArrangeId() != null, MesTaskArrangeEntity::getId, query.afterArrangeId())
                .orderByAsc(MesTaskArrangeEntity::getId).last("LIMIT " + (TOOLING_PAGE_SIZE + 1)));
        var units = toolingUnits(operation.getToolingAllocationSnapshot());
        var rows = dispatches.stream().limit(TOOLING_PAGE_SIZE).map(row -> dispatchTooling(row, units)).toList();
        return new MesPlanToolingExecution.Page(tenant.toString(), factory, task.getId().toString(), task.getCode(),
                task.getSourceRequestId(), operation.getId().toString(), operation.getCode(), node, LocalDateTime.now(),
                toolingCodes(operation.getPlannedToolingCodes()), rows, dispatches.size() > TOOLING_PAGE_SIZE);
    }

    /** 分页内的单张派工沿原领用规则选择当前轮次。实扣和固定承付派工均取原执行记录。 */
    private MesPlanToolingExecution.Dispatch dispatchTooling(MesTaskArrangeEntity row, Map<String, String> units) {
        require(StrUtil.isNotBlank(row.getCode()) && arrangeMapper.selectCount(new LambdaQueryWrapper<MesTaskArrangeEntity>()
                .eq(MesTaskArrangeEntity::getTenantId, row.getTenantId())
                .eq(MesTaskArrangeEntity::getFactoryCode, row.getFactoryCode())
                .eq(MesTaskArrangeEntity::getTaskCode, row.getTaskCode())
                .eq(MesTaskArrangeEntity::getProduceTaskCode, row.getProduceTaskCode())
                .eq(MesTaskArrangeEntity::getCode, row.getCode())) == 1, "派工编号缺失或不唯一，无法核对实物工装");
        var scope = pieceReworkTooling.scope(row);
        List<MesToolingExecutionEntity> executions = scope.installed()
                ? toolingExecutions.attemptHistory(row.getTenantId(), row.getFactoryCode(), row.getTaskCode(),
                            row.getProduceTaskCode(), row.getCode()).stream()
                        .filter(execution -> Objects.equals(execution.getCompletionVersion(), scope.version())).toList()
                : toolingExecutions.selectList(pieceReworkTooling.current(row, scope)
                        .orderByAsc(MesToolingExecutionEntity::getToolingCode));
        var tools = executions.stream().map(execution -> new MesPlanToolingExecution.Tooling(execution.getToolingCode(),
                execution.getStatus(), decimal(execution.getPlannedLifeUsage()), decimal(execution.getActualLifeUsage()),
                execution.getCheckInTime(), execution.getStartTime(), execution.getReleaseTime(),
                StrUtil.blankToDefault(execution.getLifeConsumptionRequestId(), execution.getReusedFixedRequestId()),
                units.get(execution.getToolingCode()),
                StrUtil.blankToDefault(execution.getFixedChargeArrangeCode(), execution.getReusedFixedArrangeCode()))).toList();
        return new MesPlanToolingExecution.Dispatch(row.getId().toString(), row.getCode(), row.getShiftCode(),
                row.getStatus(), StrUtil.blankToDefault(row.getActualWorksiteCode(), row.getPlannedWorksiteCode()),
                row.getPlannedDeviceCode(), toolingCodes(row.getPlannedToolingCodes()), scope.version(), tools,
                toolingChangeover.read(row));
    }

    private static List<String> toolingCodes(String codes) {
        return StrUtil.isBlank(codes) ? List.of() : StrUtil.splitTrim(codes, ',');
    }

    /** 工装用量按工序冻结的计量单位解释。缺失或同一实物出现不同单位时，保留原量并让单位待核。 */
    private static Map<String, String> toolingUnits(String allocationSnapshot) {
        if (StrUtil.isBlank(allocationSnapshot)) {
            return Map.of();
        }
        try {
            var allocation = JSONUtil.parseObj(allocationSnapshot);
            var selected = allocation.getJSONArray("selected");
            if (!Boolean.TRUE.equals(allocation.get("verified")) || selected == null) {
                return Map.of();
            }
            Map<String, String> units = new HashMap<>();
            Set<String> conflicts = new HashSet<>();
            for (var value : selected) {
                if (!(value instanceof JSONObject item)) {
                    continue;
                }
                String code = item.getStr("toolingCode");
                String unit = item.getStr("lifeUnit");
                if (StrUtil.isBlank(code) || StrUtil.isBlank(unit)) {
                    continue;
                }
                String previous = units.putIfAbsent(code, unit);
                if (previous != null && !previous.equals(unit)) {
                    conflicts.add(code);
                }
            }
            conflicts.forEach(units::remove);
            return units;
        } catch (cn.hutool.json.JSONException malformed) {
            return Map.of();
        }
    }

    /** 实时进度、报工翻页和入库钻取均凭原接单身份定位工单，不能只凭业务编码取数。 */
    private MesTaskEntity receivedOrder(MesDispatchedOrderProgressDTO.Query query, Long tenant, String factory) {
        require(tenant != null && tenant > 0 && query != null && query.taskId() != null && query.taskId() > 0
                        && Objects.equals(factory, query.factoryCode()) && StrUtil.isNotBlank(query.taskCode())
                        && query.requestId() != null && query.requestId().matches("PLAN_(ISSUE|APS_BATCH):[1-9][0-9]{0,18}"),
                "请从当前工厂的 MES 接单回执核对原工单");
        var task = baseMapper.selectOne(new LambdaQueryWrapper<MesTaskEntity>()
                .eq(MesTaskEntity::getTenantId, tenant).eq(MesTaskEntity::getFactoryCode, factory)
                .eq(MesTaskEntity::getId, query.taskId()).eq(MesTaskEntity::getCode, query.taskCode())
                .eq(MesTaskEntity::getSourceRequestId, query.requestId()));
        require(task != null, "当前工厂未找到与原接单回执一致的工单");
        boolean batchOrder = query.requestId().startsWith("PLAN_APS_BATCH:");
        // 合批单也保存主计划号。必须由原接单协议和 MES 批次身份共同确认，才可解释其来源。
        if (batchOrder) {
            require(task.getApsBatchId() != null && StrUtil.isNotBlank(task.getApsBatchNo())
                            && query.requestId().equals("PLAN_APS_BATCH:" + task.getApsBatchId()),
                    "原接单请求与 MES 工单的执行批次不一致");
        } else {
            require(task.getApsBatchId() == null && StrUtil.isBlank(task.getApsBatchNo()),
                    "普通计划回执与 MES 工单的执行批次不一致");
        }
        return task;
    }

    /** {@inheritDoc} 页内数量与工序归属在同一 MES 快照内读取。 */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public MesDispatchedOrderProgressDTO.FinalReportPage finalReports(MesDispatchedOrderProgressDTO.Query query,
            Long beforeReportId) {
        require(beforeReportId == null || beforeReportId > 0, "报工翻页起点无效");
        var scope = finalReportScope(query);
        // 列表核算末序数量，并保留原报工渠道与采集号，供计划员按权限另查设备换算凭证。
        var rows = reportMapper.selectList(scopedFinalReports(scope)
                .select(MesTaskReportEntity::getId, MesTaskReportEntity::getArrangeCode, MesTaskReportEntity::getReportTime,
                        MesTaskReportEntity::getReportUnit, MesTaskReportEntity::getExecutionKind, MesTaskReportEntity::getStatus,
                        MesTaskReportEntity::getReportNum, MesTaskReportEntity::getCorrectedReportNum,
                        MesTaskReportEntity::getEffectiveReportNum, MesTaskReportEntity::getQualityQuantityStatus,
                        MesTaskReportEntity::getQualityReleasedNum, MesTaskReportEntity::getQualityPendingNum,
                        MesTaskReportEntity::getQualityRejectedNum, MesTaskReportEntity::getType,
                        MesTaskReportEntity::getSourceEventId, MesTaskReportEntity::getReportMode)
                .lt(beforeReportId != null, MesTaskReportEntity::getId, beforeReportId)
                .orderByDesc(MesTaskReportEntity::getId).last("LIMIT " + (FINAL_REPORT_PAGE_SIZE + 1)));
        var page = rows.stream().limit(FINAL_REPORT_PAGE_SIZE).map(this::finalReportRow).toList();
        String next = rows.size() > FINAL_REPORT_PAGE_SIZE ? page.get(FINAL_REPORT_PAGE_SIZE - 1).reportId() : null;
        return new MesDispatchedOrderProgressDTO.FinalReportPage(scope.task().getTenantId().toString(),
                scope.task().getFactoryCode(), scope.task().getId().toString(), scope.task().getCode(),
                scope.task().getSourceRequestId(), scope.operation().getId().toString(), scope.operation().getCode(),
                page, next);
    }

    /** {@inheritDoc} 组织、末序报工、原过站与同卡履历在同一快照内核对。 */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public MesReportTravelerDTO finalReportTraveler(MesDispatchedOrderProgressDTO.Query query, Long reportId, Long beforePassId) {
        require(reportId != null && reportId > 0 && (beforePassId == null || beforePassId > 0), "请选择原报工及有效过站游标");
        var scope = finalReportScope(query);
        var report = reportMapper.selectOne(scopedFinalReports(scope).eq(MesTaskReportEntity::getId, reportId));
        require(report != null && (StrUtil.isBlank(report.getReportMode()) || "TRANSFER_CARD".equals(report.getReportMode()))
                        && report.getRouteReturnId() == null,
                "所选报工不属于原工单的末序普通流转卡产出");
        return travelerHistory.forReport(scope.task(), scope.operation().getId(), report, beforePassId);
    }

    /** {@inheritDoc} 初封和移箱可能并行发生，原报工和所有装箱记录在同一快照内读取。 */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public MesDispatchedOrderProgressDTO.ReportPackaging finalReportPackaging(MesDispatchedOrderProgressDTO.Query query, Long reportId) {
        require(reportId != null && reportId > 0, "请选择原末序报工");
        var scope = finalReportScope(query);
        var report = reportMapper.selectOne(scopedFinalReports(scope).eq(MesTaskReportEntity::getId, reportId));
        require(report != null, "所选报工不属于原工单的末序产出");
        return packagingReader.read(scope.task(), scope.operation().getId(), report);
    }

    /** {@inheritDoc} 报工和最新核定取自同一快照，另一笔尚未核定不会使本笔的已确认份额失效。 */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public MesDispatchedOrderProgressDTO.ReportShares finalReportShares(MesDispatchedOrderProgressDTO.Query query, Long reportId) {
        require(reportId != null && reportId > 0, "请选择原末序报工");
        var scope = finalReportScope(query);
        var task = scope.task();
        var proof = reportSourceService.taskEvidence(task.getId());
        if (!proof.getGaps().isEmpty()) {
            throw new CheckedException(proof.getGaps().get(0));
        }
        var report = proof.getReports().stream()
                .filter(row -> reportId.toString().equals(row.getReportId()))
                .findFirst().orElseThrow(() -> new CheckedException("所选报工不属于原工单的末序产出"));
        var rows = allocationMapper.selectList(new LambdaQueryWrapper<MesApsBatchAllocationEntity>()
                .eq(MesApsBatchAllocationEntity::getTenantId, task.getTenantId())
                .eq(MesApsBatchAllocationEntity::getFactoryCode, task.getFactoryCode())
                .eq(MesApsBatchAllocationEntity::getMesTaskId, task.getId())
                .orderByAsc(MesApsBatchAllocationEntity::getAllocationSeq, MesApsBatchAllocationEntity::getId));
        List<MesDispatchedOrderProgressDTO.ReportShare> shares;
        if (task.getApsBatchId() == null) {
            require(rows.isEmpty() && StrUtil.isNotBlank(task.getPlanNo()), "普通工单缺少唯一直接来源");
            String issueId = task.getSourceRequestId().substring("PLAN_ISSUE:".length());
            shares = List.of(new MesDispatchedOrderProgressDTO.ReportShare(issueId, task.getPlanNo(), report.getEffectiveQuantity()));
        } else {
            String gap = batchSourceGap(task, rows);
            require(gap == null, gap);
            // 旧核定即使保留原始份额，也只有 ASSIGNED 版本可以作为当前计划产出。
            var confirmed = report.getAllocations().stream().collect(Collectors.toMap(
                    MesReportSourceAssignmentDTO.Allocation::getAllocationId, MesReportSourceAssignmentDTO.Allocation::getQuantity));
            shares = rows.stream().map(row -> {
                String contribution = switch (report.getAssignmentState()) {
                    case "DIRECT" -> report.getEffectiveQuantity();
                    case "ASSIGNED" -> confirmed.getOrDefault(row.getId().toString(), "0");
                    case "REVERSED" -> "0";
                    case "UNASSIGNED", "STALE" -> null;
                    default -> throw new CheckedException("报工来源核定状态待核");
                };
                return new MesDispatchedOrderProgressDTO.ReportShare(row.getIssueId().toString(), row.getIssueNo(), contribution);
            }).toList();
        }
        return new MesDispatchedOrderProgressDTO.ReportShares(task.getTenantId().toString(), task.getFactoryCode(),
                task.getId().toString(), task.getCode(), task.getSourceRequestId(), scope.operation().getId().toString(),
                report.getReportId(), report.getOriginalQuantity(), report.getEffectiveQuantity(), report.getAssignmentState(), shares);
    }

    /** {@inheritDoc} 仅按所选报工读取原快照，列表翻页时无需加载质量依据。 */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public MesDispatchedOrderProgressDTO.ReportInspections finalReportInspections(
            MesDispatchedOrderProgressDTO.Query query, Long reportId) {
        require(reportId != null && reportId > 0, "请选择原末序报工");
        var scope = finalReportScope(query);
        var report = reportMapper.selectOne(scopedFinalReports(scope)
                .select(MesTaskReportEntity::getId, MesTaskReportEntity::getTaskCode, MesTaskReportEntity::getProduceTaskCode,
                        MesTaskReportEntity::getQualityTaskIds, MesTaskReportEntity::getQualityEvidenceFingerprint,
                        MesTaskReportEntity::getQualityEvidenceSnapshot)
                .eq(MesTaskReportEntity::getId, reportId));
        require(report != null, "所选报工不属于原工单的末序产出");
        var task = scope.task();
        var references = MesReportQualityLinks.read(dispatchHistoryMapper, task.getTenantId(), task.getFactoryCode(), report);
        return new MesDispatchedOrderProgressDTO.ReportInspections(task.getTenantId().toString(), task.getFactoryCode(),
                task.getId().toString(), task.getCode(), task.getSourceRequestId(), scope.operation().getId().toString(),
                scope.operation().getCode(), report.getId().toString(), references);
    }

    /** {@inheritDoc} 先核末序报工归属；空入库账同样须属于当前工单。 */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public MesReportInboundLedger finalReportInbound(MesDispatchedOrderProgressDTO.Query query, Long reportId, int page) {
        require(reportId != null && reportId > 0 && page > 0, "请选择原报工并核对页码");
        var scope = finalReportScope(query);
        require(reportMapper.exists(scopedFinalReports(scope).eq(MesTaskReportEntity::getId, reportId)),
                "所选报工不属于原工单的末序产出");
        return ledgerReader.read(reportId, page);
    }

    /** 旧报工只留工单号和工序任务号，两个编码在对应范围内都须唯一。 */
    private FinalReportScope finalReportScope(MesDispatchedOrderProgressDTO.Query query) {
        String factory = factoryAccess.require("read");
        Long tenant = TenantContextHolder.getTenantId();
        var task = receivedOrder(query, tenant, factory);
        require(baseMapper.selectCount(new LambdaQueryWrapper<MesTaskEntity>()
                .eq(MesTaskEntity::getTenantId, tenant).eq(MesTaskEntity::getFactoryCode, factory)
                .eq(MesTaskEntity::getCode, task.getCode())) == 1, "当前工厂工单号重复，请核实原工单");
        var terminals = operationMapper.selectList(orderOperations(task)
                .select(MesProduceTaskEntity::getId, MesProduceTaskEntity::getCode)
                .eq(MesProduceTaskEntity::getLastRoute, true)
                .last("LIMIT 2"));
        require(terminals.size() == 1 && StrUtil.isNotBlank(terminals.get(0).getCode()), "工单尚未确定唯一末序任务");
        var terminal = terminals.get(0);
        require(operationMapper.selectCount(orderOperations(task).eq(MesProduceTaskEntity::getCode, terminal.getCode())) == 1,
                "工单的末序任务号重复，请核实工序身份");
        return new FinalReportScope(task, terminal);
    }

    private LambdaQueryWrapper<MesProduceTaskEntity> orderOperations(MesTaskEntity task) {
        return new LambdaQueryWrapper<MesProduceTaskEntity>()
                .eq(MesProduceTaskEntity::getTenantId, task.getTenantId())
                .eq(MesProduceTaskEntity::getFactoryCode, task.getFactoryCode())
                .eq(MesProduceTaskEntity::getTaskCode, task.getCode());
    }

    /** 原标识退回重过站不增加新产出。保留冲销及历史状态，以便核对原分配。 */
    private LambdaQueryWrapper<MesTaskReportEntity> scopedFinalReports(FinalReportScope scope) {
        return new LambdaQueryWrapper<MesTaskReportEntity>()
                .eq(MesTaskReportEntity::getTenantId, scope.task().getTenantId())
                .eq(MesTaskReportEntity::getFactoryCode, scope.task().getFactoryCode())
                .eq(MesTaskReportEntity::getTaskCode, scope.task().getCode())
                .eq(MesTaskReportEntity::getProduceTaskCode, scope.operation().getCode())
                .and(kind -> kind.isNull(MesTaskReportEntity::getExecutionKind)
                        .or().ne(MesTaskReportEntity::getExecutionKind, MesIdentifierRouteReturnCoordinator.ROUTE_RETURN));
    }

    private MesDispatchedOrderProgressDTO.FinalReport finalReportRow(MesTaskReportEntity report) {
        var balance = MesBoxReportSources.currentReport(report);
        return new MesDispatchedOrderProgressDTO.FinalReport(balance.reportId(), report.getArrangeCode(),
                time(report.getReportTime()), balance.unit(), report.getStatus(), decimal(report.getReportNum()),
                balance.effective(), balance.released(), balance.pending(), balance.rejected(), report.getType(),
                "AUTO".equals(report.getType()) ? report.getSourceEventId() : null, report.getReportMode());
    }

    private record FinalReportScope(MesTaskEntity task, MesProduceTaskEntity operation) {
    }

    /** 报工来源可以尚未核定。入库按本工单独立分配账核平后展示，保留历史空值。 */
    private List<MesDispatchedOrderProgressDTO.Source> orderSources(MesTaskEntity task, boolean batchOrder,
            List<MesApsBatchAllocationEntity> allocations, MesReportSourceAssignmentDTO.Preview proof, List<String> gaps) {
        boolean reportsComplete = Boolean.TRUE.equals(proof.getSourceComplete());
        if (!batchOrder) {
            if (StrUtil.isBlank(task.getPlanNo()) || !allocations.isEmpty()) {
                gaps.add("普通工单缺少唯一直接来源或出现额外批次分配，请核对原接单");
                return List.of();
            }
            BigDecimal net = directInboundNet(task);
            if (net == null) {
                gaps.add("工单入库申请净量待核");
            }
            // 普通接单协议已核实为 PLAN_ISSUE:<计划主键>，主键直接沿原请求传回计划端。
            String issueId = task.getSourceRequestId().substring("PLAN_ISSUE:".length());
            return List.of(new MesDispatchedOrderProgressDTO.Source(issueId, task.getPlanNo(),
                    decimal(task.getNoticeNum()), reportsComplete ? proof.getLiveReportedQuantity() : null, decimal(net)));
        }

        String gap = batchSourceGap(task, allocations);
        if (gap != null) {
            gaps.add(gap);
            return List.of();
        }
        boolean balanced = inboundSharesBalance(task, allocations);
        if (!balanced) {
            gaps.add("来源入库申请净量缺失、越界或与工单合计不符");
        }
        Map<String, String> reported = new HashMap<>();
        if (reportsComplete) {
            for (var source : proof.getSources()) {
                reported.put(source.getAllocationId(), source.getAssignedQuantity());
            }
        }
        return allocations.stream().map(row -> new MesDispatchedOrderProgressDTO.Source(row.getIssueId().toString(),
                row.getIssueNo(), decimal(row.getAllocatedQuantity()), reported.get(row.getId().toString()),
                balanced ? decimal(row.getInStockQuantity()) : null)).toList();
    }

    /** 普通接单只有一个来源。未登记的历史量和负数都不能作为计划的申请净量。 */
    private BigDecimal directInboundNet(MesTaskEntity task) {
        BigDecimal net = task.getInStockNum();
        return net == null || net.signum() < 0 ? null : net;
    }

    /** 在冻结来源已确认后核全单入库分摊。任一行缺量、越界或合计不符，各来源均保留待核。 */
    private boolean inboundSharesBalance(MesTaskEntity task, List<MesApsBatchAllocationEntity> rows) {
        BigDecimal net = BigDecimal.ZERO;
        for (var row : rows) {
            BigDecimal value = row.getInStockQuantity();
            if (value == null || value.signum() < 0 || value.compareTo(row.getAllocatedQuantity()) > 0) {
                return false;
            }
            net = net.add(value);
        }
        return task.getInStockNum() != null && net.compareTo(task.getInStockNum()) == 0;
    }

    /** 工单与计划双向查询共用同一冻结来源判定，缺证时保留可供岗位核查的具体原因。 */
    /** 取证和缺料改期共用接单指纹、来源唯一性与分配量守恒检查。 */
    static String batchSourceGap(MesTaskEntity task, List<MesApsBatchAllocationEntity> rows) {
        Set<Long> issueIds = new HashSet<>();
        Set<String> issueNos = new HashSet<>();
        BigDecimal allocated = BigDecimal.ZERO;
        for (var row : rows) {
            if (!Objects.equals(row.getApsBatchId(), task.getApsBatchId())
                    || !Objects.equals(row.getApsBatchNo(), task.getApsBatchNo())
                    || !Objects.equals(row.getApsTaskId(), task.getApsTaskId())
                    || StrUtil.isBlank(task.getApsBatchFingerprint())
                    || !Objects.equals(row.getApsBatchFingerprint(), task.getApsBatchFingerprint())
                    || !Objects.equals(row.getMesTaskCode(), task.getCode())
                    || row.getIssueId() == null || !issueIds.add(row.getIssueId())
                    || StrUtil.isBlank(row.getIssueNo()) || !issueNos.add(row.getIssueNo())
                    || !positive(row.getAllocatedQuantity())) {
                return "来源计划与原工单的冻结批次或分配行不一致";
            }
            allocated = allocated.add(row.getAllocatedQuantity());
        }
        if (rows.isEmpty() || task.getNoticeNum() == null || allocated.compareTo(task.getNoticeNum()) != 0) {
            return "冻结来源分配量与原工单不符";
        }
        return null;
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public MesPlanExecutionEvidenceDTO.Evidence query(MesPlanExecutionEvidenceDTO.Query query) {
        String factory = factoryAccess.require("read");
        require(query != null && Objects.equals(factory, query.getFactoryCode()) && query.getPlanNos() != null
                        && !query.getPlanNos().isEmpty() && query.getPlanNos().size() <= 500
                        && query.getPlanNos().stream().allMatch(no -> StrUtil.isNotBlank(no) && no.length() <= 100)
                        && query.getPlanNos().stream().distinct().count() == query.getPlanNos().size(),
                "计划执行取证须指定实际工厂及1至500个不重复精确计划号");
        Long tenant = TenantContextHolder.getTenantId();
        // 使用MES自己的查询起点作为补录边界；结束时刻会把查询期间正常提交误当作旧补录。
        LocalDateTime snapshotStartedAt = LocalDateTime.now();
        Long candidate = query.getSchedulingTaskId();
        require(candidate == null || candidate > 0, "APS 候选任务主键无效");
        List<MesApsBatchAllocationEntity> requested = allocationMapper.selectList(new LambdaQueryWrapper<MesApsBatchAllocationEntity>()
                .eq(MesApsBatchAllocationEntity::getTenantId, tenant).eq(MesApsBatchAllocationEntity::getFactoryCode, factory)
                .eq(candidate != null, MesApsBatchAllocationEntity::getApsTaskId, candidate)
                .in(candidate == null, MesApsBatchAllocationEntity::getIssueNo, query.getPlanNos())
                .orderByAsc(MesApsBatchAllocationEntity::getId).last("LIMIT 5001"));
        within(requested.size(), 5000, "来源分配");
        List<Long> ids = requested.stream().map(MesApsBatchAllocationEntity::getMesTaskId).filter(Objects::nonNull).distinct().toList();
        List<MesTaskEntity> tasks = baseMapper.selectList(new LambdaQueryWrapper<MesTaskEntity>()
                .eq(MesTaskEntity::getTenantId, tenant).eq(MesTaskEntity::getFactoryCode, factory)
                .eq(candidate != null, MesTaskEntity::getApsTaskId, candidate)
                .and(candidate == null, part -> {
                    part.in(MesTaskEntity::getPlanNo, query.getPlanNos());
                    if (!ids.isEmpty()) {
                        part.or().in(MesTaskEntity::getId, ids);
                    }
                }).orderByAsc(MesTaskEntity::getId).last("LIMIT 5001"));
        within(tasks.size(), 5000, "MES工单");
        List<Long> taskIds = tasks.stream().map(MesTaskEntity::getId).toList();
        // 与本次取证处于同一个MES一致性快照，整版批量查询，不逐工单轮询。
        var reportSourceEvidence = reportSourceService.taskEvidenceBatch(taskIds);
        boolean includeEvents = Boolean.TRUE.equals(query.getIncludeProductionEvents());
        var offlineEvidence = includeEvents
                ? productionEventReader.auditEvidence(new ArrayList<>(reportSourceEvidence.values()), factory) : null;
        List<String> codes = tasks.stream().map(MesTaskEntity::getCode).filter(StrUtil::isNotBlank).distinct().toList();
        List<MesApsBatchAllocationEntity> allocations = taskIds.isEmpty() ? List.of()
                : allocationMapper.selectList(new LambdaQueryWrapper<MesApsBatchAllocationEntity>()
                .eq(MesApsBatchAllocationEntity::getTenantId, tenant).eq(MesApsBatchAllocationEntity::getFactoryCode, factory)
                .in(MesApsBatchAllocationEntity::getMesTaskId, taskIds)
                .orderByAsc(MesApsBatchAllocationEntity::getId).last("LIMIT 10001"));
        within(allocations.size(), 10000, "完整物理工单分配");
        List<MesProduceTaskEntity> operations = codes.isEmpty() ? List.of()
                : operationMapper.selectList(new LambdaQueryWrapper<MesProduceTaskEntity>()
                .eq(MesProduceTaskEntity::getTenantId, tenant).eq(MesProduceTaskEntity::getFactoryCode, factory)
                .in(MesProduceTaskEntity::getTaskCode, codes).orderByAsc(MesProduceTaskEntity::getId).last("LIMIT 20001"));
        within(operations.size(), 20000, "MES工序");
        var heldOperations = outsourceCustody.operationsWithCustody(tenant, factory,
                operations.stream().map(MesProduceTaskEntity::getId).toList());
        var confirmedOutsourceOperations = outsourceResults.heldQuantities(tenant, factory, operations).keySet();
        List<String> operationCodes = operations.stream().map(MesProduceTaskEntity::getCode).filter(StrUtil::isNotBlank).toList();
        List<MesTaskArrangeEntity> arrangements = operationCodes.isEmpty() ? List.of()
                : arrangeMapper.selectList(new LambdaQueryWrapper<MesTaskArrangeEntity>()
                .eq(MesTaskArrangeEntity::getTenantId, tenant).eq(MesTaskArrangeEntity::getFactoryCode, factory)
                .in(MesTaskArrangeEntity::getProduceTaskCode, operationCodes)
                .orderByAsc(MesTaskArrangeEntity::getId).last("LIMIT 20001"));
        within(arrangements.size(), 20000, "MES派工");
        Map<Long, List<MesApsBatchAllocationEntity>> byTask = allocations.stream()
                .collect(Collectors.groupingBy(MesApsBatchAllocationEntity::getMesTaskId));
        Map<String, List<MesProduceTaskEntity>> operationsByTask = operations.stream()
                .collect(Collectors.groupingBy(MesProduceTaskEntity::getTaskCode));
        Map<String, List<MesTaskArrangeEntity>> arrangementsByOperation = arrangements.stream()
                .collect(Collectors.groupingBy(MesTaskArrangeEntity::getProduceTaskCode));
        Map<String, MesPlanExecutionEvidenceDTO.Plan> plans = new LinkedHashMap<>();
        List<MesPlanExecutionEvidenceDTO.BatchOrder> batchOrders = new ArrayList<>();
        query.getPlanNos().forEach(no -> plans.put(no, new MesPlanExecutionEvidenceDTO.Plan()
                .setPlanNo(no).setLinks(new ArrayList<>()).setGaps(new ArrayList<>())));
        LocalDateTime observedAt = LocalDateTime.now();
        for (MesTaskEntity task : tasks) {
            List<MesApsBatchAllocationEntity> taskAllocations = byTask.getOrDefault(task.getId(), List.of());
            List<MesProduceTaskEntity> taskOperations = operationsByTask.getOrDefault(task.getCode(), List.of());
            List<MesTaskArrangeEntity> taskArrangements = taskOperations.stream()
                    .flatMap(operation -> arrangementsByOperation.getOrDefault(operation.getCode(), List.of()).stream()).toList();
            boolean hasOutsourceCustody = taskOperations.stream().anyMatch(row -> heldOperations.contains(row.getId()));
            List<String> gaps = validateTask(task, taskAllocations, taskOperations, confirmedOutsourceOperations);
            var sourceProof = reportSourceEvidence.get(task.getId());
            require(sourceProof != null, "末序报工来源证据未完整返回");
            if (candidate != null) {
                if (task.getFinishTime() != null && taskOperations.stream().anyMatch(op -> op.getFinishTime() == null
                        || op.getFinishTime().isAfter(task.getFinishTime()))) {
                    gaps.add("工单 " + task.getCode() + " 的完工时刻未覆盖全部实际工序");
                }
                require(task.getApsBatchId() != null && StrUtil.isNotBlank(task.getApsBatchNo())
                                && Objects.equals(task.getSourceRequestId(), "PLAN_APS_BATCH:" + task.getApsBatchId())
                                && taskAllocations.stream().allMatch(row -> Objects.equals(candidate, row.getApsTaskId())
                                && Objects.equals(task.getApsBatchId(), row.getApsBatchId())
                                && Objects.equals(task.getApsBatchNo(), row.getApsBatchNo())
                                && plans.containsKey(row.getIssueNo())),
                        "批次工单的原接单号、来源或 APS 批次身份与候选范围不一致");
                batchOrders.add(new MesPlanExecutionEvidenceDTO.BatchOrder(task.getApsBatchId().toString(),
                        task.getApsBatchNo(), task.getSourceRequestId(), task.getId().toString(), task.getCode(),
                        task.getPlanNo(), task.getMatCode(), decimal(task.getNoticeNum()), sourceProof.getFingerprint(),
                        MesApsScheduleSyncServiceImpl.operationStates(taskOperations, taskArrangements, heldOperations)));
            }
            gaps.addAll(sourceProof.getGaps());
            if (taskArrangements.stream().anyMatch(row -> row.getStatus() == null || !STATUSES.contains(row.getStatus())
                    || row.getCompleteNum() == null || row.getCompleteNum().signum() < 0
                    || row.getStartTime() == null && (positive(row.getCompleteNum())
                    || Set.of("PRODUCT", "PAUSE", "FINISH").contains(StrUtil.blankToDefault(row.getStatus(), "UNKNOWN")))
                    || row.getFinishTime() != null && (row.getStartTime() == null
                    || row.getFinishTime().isBefore(row.getStartTime())))) {
                gaps.add("工单" + task.getCode() + "派工状态或数量不可核验");
            }
            // 在制量来自完整末序报工核定，不读取完工时比例结算字段冒充来源实际报工。
            if (taskAllocations.isEmpty()) {
                MesPlanExecutionEvidenceDTO.Plan plan = plans.get(task.getPlanNo());
                if (plan != null) {
                    plan.getGaps().addAll(gaps);
                    var sourceLink = link(task, null, taskOperations, taskArrangements, sourceProof,
                            candidate == null || includeEvents, hasOutsourceCustody);
                    if (includeEvents) sourceLink.setProductionSnapshotStartedAt(snapshotStartedAt.toString())
                            .setProductionObservedAt(observedAt.toString());
                    if (includeEvents)
                        productionEventReader.populate(sourceLink, sourceProof, offlineEvidence, observedAt);
                    plan.getLinks().add(sourceLink);
                }
            } else {
                for (MesApsBatchAllocationEntity allocation : taskAllocations) {
                    MesPlanExecutionEvidenceDTO.Plan plan = plans.get(allocation.getIssueNo());
                    if (plan != null) {
                        plan.getGaps().addAll(gaps);
                        var sourceLink = link(task, allocation, taskOperations, taskArrangements, sourceProof,
                                candidate == null || includeEvents, hasOutsourceCustody);
                        if (includeEvents) sourceLink.setProductionSnapshotStartedAt(snapshotStartedAt.toString())
                                .setProductionObservedAt(observedAt.toString());
                        if (includeEvents)
                            productionEventReader.populate(sourceLink, sourceProof, offlineEvidence, observedAt);
                        plan.getLinks().add(sourceLink);
                    }
                }
                if (plans.containsKey(task.getPlanNo()) && taskAllocations.stream()
                        .noneMatch(row -> Objects.equals(task.getPlanNo(), row.getIssueNo()))) {
                    plans.get(task.getPlanNo()).getGaps().add("工单" + task.getCode() + "直接计划与APS分配来源矛盾");
                }
            }
        }
        for (MesApsBatchAllocationEntity allocation : requested) {
            if (!taskIds.contains(allocation.getMesTaskId())) {
                require(plans.containsKey(allocation.getIssueNo()), "候选中存在跨来源或失去原工单的分配行");
                plans.get(allocation.getIssueNo()).getGaps().add("分配" + allocation.getId() + "缺少当前组织有效工单");
            }
        }
        return new MesPlanExecutionEvidenceDTO.Evidence().setTenantId(tenant).setFactoryCode(factory)
                .setSchedulingTaskId(candidate == null ? null : candidate.toString())
                .setBatchOrders(candidate == null ? null : batchOrders)
                .setObservedAt(observedAt.toString()).setPlans(new ArrayList<>(plans.values()));
    }

    private List<String> validateTask(MesTaskEntity task, List<MesApsBatchAllocationEntity> allocations,
                                      List<MesProduceTaskEntity> operations, Set<Long> confirmedOutsourceOperations) {
        List<String> gaps = new ArrayList<>();
        if (StrUtil.isBlank(task.getCode()) || StrUtil.isBlank(task.getMatCode()) || task.getStatus() == null
                || !TASK_STATUSES.contains(task.getStatus())) {
            gaps.add("工单" + task.getId() + "编码、产品或状态不可核验");
        }
        if (task.getNoticeNum() == null || task.getNoticeNum().signum() <= 0 || task.getCompleteNum() == null
                || task.getCompleteNum().signum() < 0 || task.getCompleteNum().compareTo(task.getNoticeNum()) > 0) {
            gaps.add("工单" + task.getCode() + "计划/当前完成数量缺失或越界");
        }
        if (task.getInStockNum() != null && (task.getInStockNum().signum() < 0 || task.getNoticeNum() != null
                && task.getInStockNum().compareTo(task.getNoticeNum()) > 0)) {
            gaps.add("工单" + task.getCode() + "当前入库量越界");
        }
        if (operations.isEmpty()) {
            gaps.add("工单" + task.getCode() + "缺少实际工序，不能认定未开工或可移动");
        }
        if (StrUtil.isNotBlank(task.getApsBatchNo()) && allocations.isEmpty()) {
            gaps.add("合批工单" + task.getCode() + "缺少完整来源分配账，禁止按直接计划补造归属");
        }
        if (!allocations.isEmpty()) {
            boolean valid = allocations.stream().allMatch(row -> Objects.equals(row.getMesTaskCode(), task.getCode())
                    && row.getIssueId() != null && StrUtil.isNotBlank(row.getIssueNo()) && row.getAllocatedQuantity() != null
                    && row.getAllocatedQuantity().signum() > 0 && row.getCompletedQuantity() != null
                    && row.getCompletedQuantity().signum() >= 0
                    && row.getCompletedQuantity().compareTo(row.getAllocatedQuantity()) <= 0);
            if (!valid || task.getNoticeNum() == null || task.getCompleteNum() == null
                    || valid && (sum(allocations, false).compareTo(task.getNoticeNum()) != 0
                    || Set.of("FINISH", "CLOSE").contains(StrUtil.blankToDefault(task.getStatus(), "UNKNOWN"))
                    && sum(allocations, true).compareTo(task.getCompleteNum()) != 0)) {
                gaps.add("工单" + task.getCode() + "完整来源分配/完成账不守恒或引用不一致");
            }
            if (allocations.stream().anyMatch(row -> row.getInStockQuantity() != null
                    && (row.getInStockQuantity().signum() < 0 || row.getAllocatedQuantity() != null
                    && row.getInStockQuantity().compareTo(row.getAllocatedQuantity()) > 0))
                    || task.getInStockNum() != null && allocations.stream().allMatch(row -> row.getInStockQuantity() != null)
                    && allocations.stream().map(MesApsBatchAllocationEntity::getInStockQuantity)
                    .reduce(BigDecimal.ZERO, BigDecimal::add).compareTo(task.getInStockNum()) != 0) {
                gaps.add("工单" + task.getCode() + "完整来源入库账越界或与物理工单不守恒");
            }
        }
        for (MesProduceTaskEntity operation : operations) {
            // 原签收确认提供实绩数，供方实际开工时刻仍为空。普通生产沿原实际时间校验。
            boolean missingStart = operation.getStartTime() == null && !confirmedOutsourceOperations.contains(operation.getId())
                    && (positive(operation.getCompleteNum())
                    || Set.of("PRODUCT", "PAUSE", "FINISH").contains(StrUtil.blankToDefault(operation.getStatus(), "UNKNOWN")));
            if (operation.getStatus() == null || !STATUSES.contains(operation.getStatus())
                    || operation.getCompleteNum() == null || operation.getCompleteNum().signum() < 0
                    || missingStart
                    || operation.getFinishTime() != null && (operation.getStartTime() == null
                    || operation.getFinishTime().isBefore(operation.getStartTime()))) {
                gaps.add("工序" + operation.getCode() + "状态、数量或实际时刻不可核验");
            }
        }
        if (task.getFinishTime() != null && (task.getStartTime() == null || task.getFinishTime().isBefore(task.getStartTime()))) {
            gaps.add("工单" + task.getCode() + "完工早于开工或缺开工时刻");
        }
        if (("FINISH".equals(task.getStatus()) || "CLOSE".equals(task.getStatus())) && task.getFinishTime() == null) {
            gaps.add("工单" + task.getCode() + "终态缺实际完工时刻，不能证明交期兑现");
        }
        return gaps;
    }

    private MesPlanExecutionEvidenceDTO.Link link(MesTaskEntity task, MesApsBatchAllocationEntity allocation,
                                                  List<MesProduceTaskEntity> operations, List<MesTaskArrangeEntity> arrangements,
                                                  MesReportSourceAssignmentDTO.Preview sourceProof,
                                                  boolean includeFullSnapshot, boolean hasOutsourceCustody) {
        boolean started = task.getStartTime() != null || task.getFinishTime() != null || positive(task.getCompleteNum())
                || positive(task.getInStockNum())
                || Set.of("PRODUCT", "PAUSE", "FINISH", "CLOSE").contains(StrUtil.blankToDefault(task.getStatus(), "UNKNOWN"))
                || operations.stream().anyMatch(row -> row.getStartTime() != null || row.getFinishTime() != null
                || positive(row.getCompleteNum()) || Set.of("PRODUCT", "PAUSE", "FINISH", "CLOSE").contains(
                StrUtil.blankToDefault(row.getStatus(), "UNKNOWN")))
                || arrangements.stream().anyMatch(row -> row.getStartTime() != null || row.getFinishTime() != null
                || positive(row.getCompleteNum()) || Set.of("PRODUCT", "PAUSE", "FINISH", "CLOSE").contains(
                StrUtil.blankToDefault(row.getStatus(), "UNKNOWN")));
        boolean movable = !started && !hasOutsourceCustody && !operations.isEmpty()
                && operations.stream().allMatch(row -> MOVABLE.contains(StrUtil.blankToDefault(row.getStatus(), "UNKNOWN")))
                && arrangements.stream().allMatch(row -> MOVABLE.contains(StrUtil.blankToDefault(row.getStatus(), "UNKNOWN"))
                && row.getStartTime() == null && row.getFinishTime() == null
                && row.getCompleteNum() != null && row.getCompleteNum().signum() == 0);
        LocalDateTime start = operations.stream().map(MesProduceTaskEntity::getStartTime).filter(Objects::nonNull)
                .min(LocalDateTime::compareTo).orElse(task.getStartTime());
        if (task.getStartTime() != null && (start == null || task.getStartTime().isBefore(start))) {
            start = task.getStartTime();
        }
        LocalDateTime arrangeStart = arrangements.stream().map(MesTaskArrangeEntity::getStartTime)
                .filter(Objects::nonNull).min(LocalDateTime::compareTo).orElse(null);
        if (arrangeStart != null && (start == null || arrangeStart.isBefore(start))) {
            start = arrangeStart;
        }
        // 直接工单也须核清物料口径。物理报工可查，但来源待核时不向计划确认产出。
        String completed = allocation == null && Boolean.TRUE.equals(sourceProof.getSourceComplete())
                ? sourceProof.getLiveReportedQuantity() : null;
        if (allocation != null && Boolean.TRUE.equals(sourceProof.getSourceComplete())) {
            var source = sourceProof.getSources().stream()
                    .filter(row -> Objects.equals(row.getAllocationId(), allocation.getId().toString())).toList();
            require(source.size() == 1, "完整报工来源证据与原APS分配行不一致");
            completed = source.get(0).getAssignedQuantity();
        }
        Set<String> pausedOperations = arrangements.stream().filter(row -> "PAUSE".equals(row.getStatus()))
                .map(MesTaskArrangeEntity::getProduceTaskCode).collect(Collectors.toSet());
        return new MesPlanExecutionEvidenceDTO.Link().setTaskId(task.getId()).setTaskCode(task.getCode())
                .setProductCode(task.getMatCode()).setRelationType(allocation == null ? "DIRECT_PLAN" : "APS_BATCH_ALLOCATION")
                .setInboundAllocationMode(task.getInboundAllocationMode())
                .setAllocationId(allocation == null ? null : allocation.getId())
                .setSourceIssueId(allocation == null ? null : allocation.getIssueId())
                .setSourceQuantity(decimal(allocation == null ? task.getNoticeNum() : allocation.getAllocatedQuantity()))
                .setCompletedQuantity(completed).setQuantityBasis(sourceProof.getQuantityBasis())
                .setSettledCompletedQuantity(decimal(task.getCompleteNum()))
                .setInStockQuantity(decimal(allocation == null ? task.getInStockNum() : allocation.getInStockQuantity()))
                .setPhysicalCompletedQuantity(sourceProof.getLiveReportedQuantity())
                .setStatus(task.getStatus()).setActualStartTime(time(start)).setActualFinishTime(time(task.getFinishTime()))
                .setStarted(started).setOperationCount(operations.size())
                .setPausedOperationCount(operations.stream().filter(row -> "PAUSE".equals(row.getStatus())
                        || pausedOperations.contains(row.getCode())).count())
                .setAllOperationsMovable(movable).setExecutionSnapshot(includeFullSnapshot
                        ? executionSnapshot(task, allocation, operations, arrangements, sourceProof) : null);
    }

    /** MPS 原契约按份额保存完整依据。批次回评另存每张工单的指纹与原始编号，避免合批重复传输整份报工履历。 */
    private String executionSnapshot(MesTaskEntity task, MesApsBatchAllocationEntity allocation,
                                     List<MesProduceTaskEntity> operations, List<MesTaskArrangeEntity> arrangements,
                                     MesReportSourceAssignmentDTO.Preview sourceProof) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("task", Arrays.asList(task.getId(), task.getCode(), task.getMatCode(), task.getPlanNo(),
                task.getApsBatchNo(), task.getStatus(), decimal(task.getNoticeNum()), decimal(task.getCompleteNum()),
                time(task.getStartTime()), time(task.getFinishTime()), decimal(task.getInStockNum())));
        snapshot.put("allocation", allocation == null ? null : Arrays.asList(allocation.getId(), allocation.getIssueId(),
                allocation.getIssueNo(), decimal(allocation.getAllocatedQuantity()), decimal(allocation.getCompletedQuantity()),
                decimal(allocation.getInStockQuantity())));
        snapshot.put("operations", operations.stream().map(row -> Arrays.asList(row.getId(), row.getCode(), row.getRouteCode(),
                row.getRouteOrder(), row.getStatus(), decimal(row.getCompleteNum()), time(row.getStartTime()), time(row.getFinishTime()))).toList());
        snapshot.put("arrangements", arrangements.stream().map(row -> Arrays.asList(row.getId(), row.getCode(), row.getStatus(),
                decimal(row.getCompleteNum()), time(row.getStartTime()), time(row.getFinishTime()))).toList());
        snapshot.put("reportSourceEvidence", sourceProof);
        return JSONUtil.toJsonStr(snapshot);
    }

    private BigDecimal sum(List<MesApsBatchAllocationEntity> rows, boolean completed) {
        return rows.stream().map(row -> completed ? row.getCompletedQuantity() : row.getAllocatedQuantity())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static boolean positive(BigDecimal quantity) {
        return quantity != null && quantity.signum() > 0;
    }

    private String decimal(BigDecimal quantity) {
        return quantity == null ? null : quantity.stripTrailingZeros().toPlainString();
    }

    private String time(LocalDateTime time) {
        return time == null ? null : time.toString();
    }

    private void within(int count, int limit, String label) {
        require(count <= limit, label + "超过" + limit + "条，禁止截断后形成完整兑现结论");
    }

    private void require(boolean valid, String message) {
        if (!valid) {
            throw new CheckedException(message);
        }
    }
}
