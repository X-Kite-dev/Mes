package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.service.MomUser;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.dto.MesExecutionContractDTO;
import com.kitex.mom.mes.dto.MesTaskReportVO;
import com.kitex.mom.mes.dto.MesQuantityTimingDTO;
import com.kitex.mom.mes.dto.MesTravelerTimingDTO;
import com.kitex.mom.mes.entity.*;
import com.kitex.mom.mes.enums.MesProduceTaskStatusEnum;
import com.kitex.mom.mes.enums.MesReportChannelEnum;
import com.kitex.mom.mes.enums.ReportModeEnum;
import com.kitex.mom.mes.mapper.MesTravelerMapper;
import com.kitex.mom.mes.service.*;
import com.kitex.mom.mes.util.MesFrozenExecutionGraph;
import com.kitex.mom.mes.util.MesPredecessorPassEvidence;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import java.util.stream.Collectors;

/**
 * PAD/APP 扫码过站查询，只返回服务器判定的工序候选，不在客户端硬编码客户路线。
 */
@Service
@RequiredArgsConstructor
public class MesStationPassQueryService {
    /** 合格报工命令按 numeric(20,6) 接收；派工及卡账可能保有更细精度。 */
    private static final BigDecimal MAX_REPORT_QUANTITY = new BigDecimal("99999999999999.999999");

    private final MesTravelerMapper travelerMapper;
    private final MesTaskArrangeService arrangeService;
    private final MesTaskService taskService;
    private final MesTaskReportService reportService;
    private final MesExecutionTemplateService executionTemplateService;
    private final MesIdentifierMappingService identifierMappingService;
    private final MesIdentifierRouteReturnCoordinator routeReturnCoordinator;
    private final MesOfflineReportPermitService offlineReportPermitService;
    private final MesActualFactoryAccessService factoryAccess;
    private final MesIdentifierBindingService identifierBindings;
    private final MesExecutionNodeReader executionNodes;
    private final MesTravelerQuantityService travelerQuantities;
	private final MesOutsourceReportInput outsourceReportInput;
	private final MesOutsourceLocalSerialInput localSerial;
    private final MesProcessTimingGuard timingGuard;
    private final MesPanelChildContinuation panelChildren;

    public Map<String, Object> preview(String transferCode) {
        return preview(transferCode, true, true);
    }

    /**
     * 载具成员一致性校验只读取实时候选，不为每个成员签发不会被使用的离线凭证。
     */
    public Map<String, Object> previewCarrierMember(String transferCode) {
        return preview(transferCode, false, false);
    }

    /**
     * 载具报工提交前使用当前报工人权限重算候选，但不签发逐件离线凭证。
     */
    public Map<String, Object> previewCarrierReportMember(String transferCode) {
        return preview(transferCode, false, true);
    }

    private Map<String, Object> preview(String transferCode, boolean issueOfflinePermit, boolean requireAssigned) {
        String identifier = StrUtil.blankToDefault(transferCode, "").trim();
        if (identifier.isEmpty()) {
            throw new CheckedException("请扫描条码或流转卡");
        }
        MomUser user = SecurityUtils.getUser();
        if (user == null || StrUtil.isBlank(user.getUsername())) {
            throw new CheckedException("无法识别当前操作人员");
        }
        String factory = factoryAccess.require("read");
        identifierBindings.assertOrdinaryScanAllowed(identifier);
        List<String> canonicalCandidates = identifierMappingService.findCanonicalCandidates(identifier);
        var panelCodes = new LinkedHashSet<>(canonicalCandidates);
        panelCodes.add(identifier);
        var panels = panelChildren.lookup(TenantContextHolder.getTenantId(), factory, panelCodes);
        List<MesTravelerEntity> travelers = travelerMapper.selectList(new LambdaQueryWrapper<MesTravelerEntity>()
                .eq(MesTravelerEntity::getTenantId, TenantContextHolder.getTenantId())
                .eq(MesTravelerEntity::getFactoryCode, factory)
                .in(MesTravelerEntity::getTravelerCode, canonicalCandidates));
        MesTravelerEntity traveler = travelers.stream().findFirst().orElse(null);
        List<MesTaskReportEntity> reports = reportService.list(new LambdaQueryWrapper<MesTaskReportEntity>()
                .eq(MesTaskReportEntity::getTenantId, TenantContextHolder.getTenantId())
                .eq(MesTaskReportEntity::getFactoryCode, factory)
                .and(item -> item.in(MesTaskReportEntity::getTransferCode, canonicalCandidates)
                        .or().eq(MesTaskReportEntity::getSubmittedIdentifier, identifier))
                .orderByAsc(MesTaskReportEntity::getReportTime));

        // 冲销/零有效量历史仍用于找原工单，但是否已过站只由公共有效证据口径判断。
        Set<String> taskCodes = reports.stream().map(MesTaskReportEntity::getTaskCode)
                .filter(StrUtil::isNotBlank).collect(Collectors.toCollection(LinkedHashSet::new));
        travelers.stream().map(MesTravelerEntity::getTaskCode)
                .filter(StrUtil::isNotBlank).forEach(taskCodes::add);
        var panelSources = panels.values().stream().map(MesPanelChildContinuation.Child::source)
                .filter(Objects::nonNull).toList();
        panelSources.stream().filter(source -> !source.crossMaterial() || source.activeReportId() != null)
                .map(source -> source.activeReportId() == null ? source.taskCode() : source.activeTaskCode())
                .filter(StrUtil::isNotBlank).forEach(taskCodes::add);
        Set<String> receivingMaterials = panelSources.stream().filter(source -> source.crossMaterial()
                        && source.blockReason() == null && source.activeReportId() == null)
                .map(source -> source.materialCode()).collect(Collectors.toSet());
		Set<Long> receivedArranges = issueOfflinePermit ? panelCodes.stream()
				.flatMap(code -> outsourceReportInput.scannedArrangements(TenantContextHolder.getTenantId(), factory, code).stream())
				.collect(Collectors.toUnmodifiableSet()) : Set.of();

        boolean firstScan = taskCodes.isEmpty() && panels.isEmpty();
        List<MesTaskArrangeEntity> arrangements;
        if (firstScan) {
            arrangements = arrangeService.list(new LambdaQueryWrapper<MesTaskArrangeEntity>()
                            .eq(MesTaskArrangeEntity::getTenantId, TenantContextHolder.getTenantId())
                            .eq(MesTaskArrangeEntity::getFactoryCode, factory)
                            .eq(MesTaskArrangeEntity::getStatus, MesProduceTaskStatusEnum.PRODUCT.name())
                            .orderByAsc(MesTaskArrangeEntity::getRouteOrder))
                    .stream().filter(item -> !requireAssigned || split(item.getWorkerCode()).contains(user.getUsername()))
                    .filter(item -> isScannableMode(item) || receivedArranges.contains(item.getId())).toList();
        } else {
            List<MesTaskArrangeEntity> known = taskCodes.isEmpty() ? List.of() : arrangeService.list(
                    new LambdaQueryWrapper<MesTaskArrangeEntity>()
                    .eq(MesTaskArrangeEntity::getTenantId, TenantContextHolder.getTenantId())
                    .eq(MesTaskArrangeEntity::getFactoryCode, factory)
                    .in(MesTaskArrangeEntity::getTaskCode, taskCodes)
                    .orderByAsc(MesTaskArrangeEntity::getRouteOrder)
                    .orderByAsc(MesTaskArrangeEntity::getDispatcherTime));
            Map<Long, MesTaskArrangeEntity> matches = new LinkedHashMap<>();
            known.forEach(row -> matches.put(row.getId(), row));
			if (!receivedArranges.isEmpty()) {
				arrangeService.list(new LambdaQueryWrapper<MesTaskArrangeEntity>()
						.eq(MesTaskArrangeEntity::getTenantId, TenantContextHolder.getTenantId())
						.eq(MesTaskArrangeEntity::getFactoryCode, factory)
						.eq(MesTaskArrangeEntity::getStatus, MesProduceTaskStatusEnum.PRODUCT.name())
						.in(MesTaskArrangeEntity::getId, receivedArranges))
						.stream().filter(row -> !requireAssigned || split(row.getWorkerCode()).contains(user.getUsername()))
						.forEach(row -> matches.putIfAbsent(row.getId(), row));
			}
            if (!receivingMaterials.isEmpty()) {
                // 跨物料按已证明的冻结子板物料找本人正在生产的首节点，再核完整工单图与实际派工。
                arrangeService.list(new LambdaQueryWrapper<MesTaskArrangeEntity>()
                                .eq(MesTaskArrangeEntity::getTenantId, TenantContextHolder.getTenantId())
                                .eq(MesTaskArrangeEntity::getFactoryCode, factory)
                                .in(MesTaskArrangeEntity::getMatCode, receivingMaterials)
                                .eq(MesTaskArrangeEntity::getStatus, MesProduceTaskStatusEnum.PRODUCT.name())
                                .eq(MesTaskArrangeEntity::getRouteExecutionSchemaVersion, MesFrozenExecutionGraph.NODE_EXECUTION_V1)
                                .eq(MesTaskArrangeEntity::getPredecessorNodeCodes, "")
                                .eq(MesTaskArrangeEntity::getReportMode, ReportModeEnum.ONE_CODE.getCode())
                                .orderByAsc(MesTaskArrangeEntity::getDispatcherTime))
                        .stream().filter(row -> !requireAssigned || split(row.getWorkerCode()).contains(user.getUsername()))
                        .forEach(row -> matches.putIfAbsent(row.getId(), row));
            }
            arrangements = List.copyOf(matches.values());
        }

        List<String> candidateTaskCodes = arrangements.stream().map(MesTaskArrangeEntity::getTaskCode)
                .filter(StrUtil::isNotBlank).distinct().toList();
        Map<String, MesFrozenExecutionGraph> graphs = Map.of();
        Map<String, String> graphFailures = Map.of();
        String graphReadBlockReason = null;
        try {
            // 首次扫码也先获取本人真实派工所属的完整工单图，不把派工主工序子集当冻结图。
            var graphBatch = executionNodes.readCandidates(TenantContextHolder.getTenantId(), factory, candidateTaskCodes);
            graphs = graphBatch.graphs();
            graphFailures = graphBatch.failures();
        } catch (IllegalArgumentException | CheckedException exception) {
            // 查询范围本身不合法时整体拒绝；单个工单坏图由独立失败目录隔离。
            graphReadBlockReason = "冻结执行图校验失败：" + exception.getMessage();
        }
        Set<String> orderCodes = new LinkedHashSet<>(taskCodes);
        orderCodes.addAll(candidateTaskCodes);
        List<MesTaskEntity> orders = orderCodes.isEmpty() ? List.of()
                : taskService.list(new LambdaQueryWrapper<MesTaskEntity>()
                .eq(MesTaskEntity::getTenantId, TenantContextHolder.getTenantId())
                .eq(MesTaskEntity::getFactoryCode, factory)
                .in(MesTaskEntity::getCode, orderCodes));
        Map<String, MesTaskEntity> orderByCode = orders.stream().collect(Collectors.toMap(
                MesTaskEntity::getCode, item -> item, (left, right) -> left, LinkedHashMap::new));

        List<MesTaskReportUnqualifiedEntity> cardDefects = null;
        List<Map<String, Object>> processList = new ArrayList<>();
        for (MesTaskArrangeEntity arrange : arrangements.stream().sorted(Comparator.comparing(item ->
                Objects.requireNonNullElse(item.getRouteOrder(), Integer.MAX_VALUE))).toList()) {
            MesProduceTaskEntity current = null;
            List<MesProduceTaskEntity> predecessors = List.of();
            String nodeBlockReason = graphReadBlockReason;
            if (nodeBlockReason == null && graphFailures.containsKey(arrange.getTaskCode())) {
                nodeBlockReason = "工单" + arrange.getTaskCode() + "冻结执行图校验失败："
                        + graphFailures.get(arrange.getTaskCode());
            }
            if (nodeBlockReason == null) {
                try {
                    MesFrozenExecutionGraph graph = graphs.get(arrange.getTaskCode());
                    if (graph == null) {
                        throw new CheckedException("缺少原工单完整实际执行图");
                    }
                    current = graph.current(arrange);
                    predecessors = graph.predecessors(current);
                } catch (IllegalArgumentException | CheckedException exception) {
                    nodeBlockReason = "冻结执行节点校验失败：" + exception.getMessage();
                }
            }
			boolean outsourced = false;
			if (nodeBlockReason == null) {
				try {
					outsourced = outsourceReportInput.requiresSources(predecessors);
				}
				catch (CheckedException exception) {
					nodeBlockReason = exception.getMessage();
				}
			}
            boolean assigned = split(arrange.getWorkerCode()).contains(user.getUsername());
            var contract = executionTemplateService.contract(arrange);
            boolean manualAllowed = contract.getAllowedTriggers().contains("MANUAL")
                    && Boolean.TRUE.equals(contract.getMobileAllowed());
            MesTaskReportVO identifierPreview = new MesTaskReportVO();
            identifierPreview.setTransferCode(identifier);
            String identifierBlockReason = null;
            String routeReturnBlockReason = null;
            ReportModeEnum reportMode = null;
            MesTaskEntity task = orderByCode.get(arrange.getTaskCode());
            try {
                if (!"NONE".equals(contract.getIdentifierNodePolicy().getAction())) {
                    throw new CheckedException("动态区段须使用精确派工单/双码实例预览，旧扫码候选和离线凭证不支持");
                }
                if (task == null) {
                    throw new CheckedException("生产工单不存在，不能解析现场标识");
                }
                reportMode = ReportModeEnum.fromCodes(contract.getReportMode(), arrange.getRouteType());
                identifierMappingService.resolve(arrange, task, reportMode, identifierPreview);
            } catch (IllegalArgumentException | CheckedException exception) {
                identifierBlockReason = exception.getMessage();
            }
			// 实际签收可定位后继派工；数量包装仍沿真实容器查询。逐标识报工在下方与解析后的规范码复核。
			boolean outsourcedQuantity = outsourced && MesOutsourceReportInput.quantityMode(reportMode);
			if (firstScan && nodeBlockReason == null && !predecessors.isEmpty()
					&& !(issueOfflinePermit && outsourced
							&& (receivedArranges.contains(arrange.getId()) || reportMode == ReportModeEnum.PACKAGE_QUANTITY))) {
				continue;
			}
            boolean identifierAllowed = identifierBlockReason == null;
            String canonicalIdentifier = identifierAllowed ? identifierPreview.getTransferCode() : null;
            if (identifierAllowed) {
                try {
                    routeReturnCoordinator.previewExecution(identifierPreview, arrange, task, reportMode);
                } catch (CheckedException exception) {
                    routeReturnBlockReason = exception.getMessage();
                }
            }
            boolean routeReturn = MesIdentifierRouteReturnCoordinator.ROUTE_RETURN.equals(
                    identifierPreview.getExecutionKind());
            String panelBlockReason = null;
            String panelSourceTask = null;
            var expectedPredecessors = predecessors;
            if (identifierAllowed && nodeBlockReason == null && routeReturnBlockReason == null) {
                try {
                    var child = panelChildren.select(panels, identifier, canonicalIdentifier);
                    var source = panelChildren.firstPass(child, arrange, current, predecessors,
                            reportMode, routeReturn, true);
                    expectedPredecessors = panelChildren.remainingPredecessors(predecessors, source);
                    if (source != null && source.crossMaterial()) {
                        panelSourceTask = source.taskCode();
                    }
                } catch (CheckedException exception) {
                    panelBlockReason = exception.getMessage();
                }
            }
            BigDecimal outsourcedRemaining = null;
            if (outsourced && identifierAllowed && nodeBlockReason == null && !routeReturn) {
                try {
                    outsourcedRemaining = outsourceReportInput.available(arrange, reportMode, predecessors, canonicalIdentifier);
                    expectedPredecessors = outsourceReportInput.ordinaryPredecessors(expectedPredecessors);
                } catch (CheckedException exception) {
                    nodeBlockReason = exception.getMessage();
                }
            }
            contract.setWholeFinalOutput(!routeReturn && task != null && current != null
                    && MesFinalOutputQuantity.wholeRequired(task, current.getLastRoute(), arrange.getLastRoute()));
            MesProduceTaskEntity actualCurrent = current;
            List<MesTaskReportEntity> nodeReports = identifierAllowed && nodeBlockReason == null
                    ? reports.stream().filter(report -> routeReturn
                            ? MesPredecessorPassEvidence.effective(report)
                            && Objects.equals(report.getTenantId(), arrange.getTenantId())
                            && Objects.equals(report.getFactoryCode(), arrange.getFactoryCode())
                            && Objects.equals(report.getTaskCode(), arrange.getTaskCode())
                            && Objects.equals(report.getTransferCode(), canonicalIdentifier)
                            && Objects.equals(report.getProduceTaskCode(), arrange.getProduceTaskCode())
                            && Objects.equals(report.getRouteReturnId(), identifierPreview.getRouteReturnId())
                            : MesPredecessorPassEvidence.matches(report, actualCurrent, canonicalIdentifier))
                    .toList() : List.of();
			// 同一份量料可分次用，同一实箱也按真实剩余容量补报。禁止以本标记的首笔数量历史挡住剩余量。
			MesTaskReportEntity passed = (outsourcedQuantity && !routeReturn) || nodeReports.isEmpty()
					? null : nodeReports.get(nodeReports.size() - 1);
            boolean identifierPredecessorGate = reportMode == ReportModeEnum.ONE_CODE
                    || reportMode == ReportModeEnum.PACKAGE_ONE_CODE || reportMode == ReportModeEnum.TRANSFER_CARD;
            // 数量模式仍由原数量/质量等门办理，不用单件关联替它构造前序证据。
            List<MesProduceTaskEntity> missingPredecessors = !routeReturn && identifierAllowed
                    && nodeBlockReason == null && identifierPredecessorGate
                    ? MesPredecessorPassEvidence.missing(expectedPredecessors, reports, canonicalIdentifier) : List.of();
            List<String> blockingPredecessorNodes = missingPredecessors.stream()
                    .map(this::nodeLabel).toList();
            boolean predecessorsPassed = nodeBlockReason == null && panelBlockReason == null && (routeReturn
                    ? routeReturnBlockReason == null : identifierAllowed && missingPredecessors.isEmpty());
            String stateReason = nodeBlockReason == null && identifierAllowed && passed == null
                    ? reportStateBlockReason(arrange, task, current, routeReturn) : null;
            boolean localContinuation = false;
            if (!routeReturn && passed == null && stateReason == null && predecessorsPassed) {
                var input = localSerial.read(arrange, reportMode, canonicalIdentifier);
                localContinuation = input.required();
                if (localContinuation && input.stockId() == null) {
                    stateReason = MesOutsourceLocalSerialInput.AWAIT_RECEIPT;
                }
            }
            BigDecimal cardAvailable = null;
            BigDecimal postedBalance = null;
            ReportLimit cardLimit = null;
            String cardBlockReason = null;
            if (reportMode == ReportModeEnum.TRANSFER_CARD && !routeReturn && identifierAllowed
                    && predecessorsPassed && stateReason == null) {
                try {
                    if (cardDefects == null && !predecessors.isEmpty()) {
                        cardDefects = travelerQuantities.defects(TenantContextHolder.getTenantId(), factory, canonicalCandidates);
                    }
                    var balance = travelerQuantities.balance(arrange, expectedPredecessors, canonicalIdentifier,
                            travelers, reports, cardDefects == null ? List.of() : cardDefects, outsourcedRemaining);
                    cardAvailable = balance.available();
                    if (passed != null && !predecessors.isEmpty()) {
                        postedBalance = balance.difference();
                    }
                    cardLimit = reportLimit(contract, cardAvailable, "本卡在当前工序已无可报量");
                    cardBlockReason = cardLimit.blockReason();
                } catch (CheckedException exception) {
                    cardBlockReason = exception.getMessage();
                }
            }
            ReportLimit nodeLimit = null;
            String quantityBlockReason = null;
            if (!routeReturn && predecessorsPassed && stateReason == null && passed == null) {
                try {
                    BigDecimal available = outsourceReportInput.combinedAvailable(reportMode, current, predecessors, outsourcedRemaining);
                    if (available != null || Boolean.TRUE.equals(contract.getWholeFinalOutput())) {
                        nodeLimit = reportLimit(contract, available, "前序已无可用量");
                        quantityBlockReason = nodeLimit.blockReason();
                    }
                } catch (CheckedException exception) {
                    quantityBlockReason = exception.getMessage();
                }
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", arrange.getId());
            row.put("transferCode", identifier);
            row.put("submittedIdentifier", identifier);
            row.put("canonicalIdentifier", canonicalIdentifier);
            row.put("identifierType", identifierAllowed
                    ? identifierPreview.getIdentifierType() : null);
            row.put("identifierMappingId", identifierAllowed
                    ? identifierPreview.getIdentifierMappingId() : null);
            row.put("arrangeCode", arrange.getCode());
            row.put("shiftCode", arrange.getShiftCode());
            row.put("shiftName", arrange.getShiftName());
            row.put("produceTaskCode", arrange.getProduceTaskCode());
            row.put("taskCode", arrange.getTaskCode());
            if (panelSourceTask != null) {
                row.put("panelSourceTaskCode", panelSourceTask);
            }
            row.put("routeCode", arrange.getRouteCode());
            row.put("routeName", arrange.getRouteName());
            row.put("sourceRouteNodeCode", arrange.getSourceRouteNodeCode());
            row.put("routeExecutionSchemaVersion", arrange.getRouteExecutionSchemaVersion());
            row.put("predecessorNodeCodes", arrange.getPredecessorNodeCodes());
            row.put("blockingPredecessorNodes", blockingPredecessorNodes);
            row.put("routeType", arrange.getRouteType());
            row.put("reportMode", contract.getReportMode());
            row.put("executionKind", identifierPreview.getExecutionKind());
            row.put("routeReturnId", identifierPreview.getRouteReturnId());
            row.put("identifierRouteVersion", identifierPreview.getIdentifierRouteVersion());
            row.put("executionContract", contract);
            row.put("workerCode", arrange.getWorkerCode());
            row.put("workerName", arrange.getWorkerName());
            row.put("matCode", arrange.getMatCode());
            row.put("matName", arrange.getMatName());
            row.put("matSpec", arrange.getMatSpec());
            row.put("noticeNum", arrange.getNoticeNum());
            row.put("completeNum", arrange.getCompleteNum());
            row.put("passNum", defaultQuantity(arrange));
            if (cardAvailable != null) {
                row.put("travelerAvailableQuantity", cardAvailable.stripTrailingZeros().toPlainString());
            }
            if (postedBalance != null) {
                row.put("travelerPostedBalance", postedBalance.stripTrailingZeros().toPlainString());
            }
            row.put("worksiteCodes", arrange.getWorksiteCodes());
            row.put("worksiteCode", arrange.getActualWorksiteCode());
            row.put("isFinish", passed != null);
            boolean postedCard = passed != null && reportMode == ReportModeEnum.TRANSFER_CARD && !routeReturn;
            row.put("reportTime", passed == null || (postedCard && nodeReports.size() > 1) ? null : passed.getReportTime());
            if (postedCard) {
                if (nodeReports.size() == 1) {
                    row.put("postedArrangeCode", passed.getArrangeCode());
                }
                if (assigned && issueOfflinePermit) {
                    // 原报工明细仅随本人派工的在线扫码返回；载具内部预览不携带个人办理明细。
                    row.putAll(postedCardDetails(nodeReports));
                }
            }
            boolean canReport = passed == null && predecessorsPassed && (!requireAssigned || assigned) && stateReason == null
                    && manualAllowed && identifierAllowed && routeReturnBlockReason == null && cardBlockReason == null && quantityBlockReason == null;
            row.put("canReport", canReport);
            // 本人暂停派工仍可在线查卡的计时依据。写报工和离线凭证继续按 canReport 判定。
            if (reportMode == ReportModeEnum.TRANSFER_CARD) {
                boolean timingReadable = assigned && passed == null && manualAllowed && identifierAllowed
                        && nodeBlockReason == null && routeReturnBlockReason == null
                        && (MesProduceTaskStatusEnum.PRODUCT.name().equals(arrange.getStatus())
                                || MesProduceTaskStatusEnum.PAUSE.name().equals(arrange.getStatus()));
                row.put("canReadTiming", timingReadable);
            }
            if (nodeLimit != null) {
                row.put("nodeReportLimit", canReport ? nodeLimit.quantity() : "0");
            }
            if (reportMode == ReportModeEnum.TRANSFER_CARD && !routeReturn && passed == null) {
                if (stateReason != null || (requireAssigned && !assigned) || !manualAllowed) {
                    row.put("travelerReportLimit", "0");
                } else if (cardLimit != null && (canReport || cardLimit.blockReason() != null)) {
                    row.put("travelerReportLimit", cardLimit.quantity());
                }
            }
            row.put("blockReason", nodeBlockReason != null ? nodeBlockReason
                    : identifierBlockReason != null ? identifierBlockReason
                    : passed != null ? "已过站" : routeReturnBlockReason != null ? routeReturnBlockReason
                    : panelBlockReason != null ? panelBlockReason
                    : !predecessorsPassed ? "等待实际前序节点：" + String.join("、", blockingPredecessorNodes)
                    : requireAssigned && !assigned ? "非本人派工" : stateReason != null ? stateReason
                    : !manualAllowed ? "执行模板未开放移动端人工报工"
                    : quantityBlockReason != null ? quantityBlockReason : cardBlockReason);
            if (canReport && issueOfflinePermit && !outsourced && !localContinuation) {
                // 在线预览时同时下发短时最小范围授权；断网后只能暂存这次已确认的候选工序。
                row.put("offlinePermit", offlineReportPermitService.issue(arrange, identifier, contract));
            }
            processList.add(row);
        }
        boolean finished = !processList.isEmpty() && processList.stream()
                .anyMatch(row -> Boolean.TRUE.equals(row.get("isFinish")) && Boolean.TRUE.equals(
                        arrangements.stream().filter(item -> Objects.equals(item.getId(), row.get("id")))
                                .map(MesTaskArrangeEntity::getLastRoute).findFirst().orElse(false)));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("transferCode", identifier);
        result.put("submittedIdentifier", identifier);
        result.put("canonicalCandidates", canonicalCandidates);
        result.put("traveler", traveler);
        result.put("finishFlag", finished);
        result.put("showHekeReport", false);
        result.put("orderList", orders);
        result.put("allProcessList", processList);
        result.put("hekeArrangeList", List.of());
        String emptyReason = panels.values().stream().map(MesPanelChildContinuation.Child::problem)
                .filter(Objects::nonNull).findFirst()
                .orElseGet(() -> panelSources.stream().map(source -> source.blockReason()).filter(Objects::nonNull)
                        .findFirst().orElse(receivingMaterials.isEmpty() ? "未找到当前人员可执行的首工序或该标识的历史工序"
                                : "未找到当前人员已开工的接收工单首序派工"));
        result.put("message", processList.isEmpty() ? emptyReason : null);
        return result;
    }

    /**
     * 固定工站按本人所选派工核对普通流转卡额度。保留工站权限及标识解析规则，预览不签发离线凭证。
     * 返回数值以原十进制文本表示，首次绑卡或已批准的退回轮次没有普通前序限额。
     */
    public Map<String, String> stationTravelerQuantity(String arrangeCode, String submitted) {
        return stationTravelerQuantity(arrangeCode, submitted, false);
    }

    /** 新工站在一致快照中核原报工和过站后账面差额，未请求原件的客户端沿用原异常合同。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, String> stationTravelerQuantity(String arrangeCode, String submitted, boolean includePostedReport) {
        var scan = resolveTraveler(arrangeCode, submitted, MesReportChannelEnum.STATION, false);
        var arrange = scan.arrange();
        var task = scan.order();
        var input = scan.resolved();
        var contract = scan.contract();
        String scanned = submitted.trim();
        String factory = arrange.getFactoryCode();
        Long tenant = arrange.getTenantId();
        Map<String, String> result = new LinkedHashMap<>();
        result.put("arrangeCode", arrange.getCode());
        result.put("submittedIdentifier", scanned);
        result.put("canonicalIdentifier", input.getTransferCode());
        result.put("executionKind", input.getExecutionKind());
        boolean approvedReturn = MesIdentifierRouteReturnCoordinator.ROUTE_RETURN.equals(input.getExecutionKind());
        var context = executionNodes.read(arrange);
        contract.setWholeFinalOutput(!approvedReturn
                && MesFinalOutputQuantity.wholeRequired(task, context.current().getLastRoute(), arrange.getLastRoute()));
        if (!approvedReturn) {
            var existing = reportService.list(new LambdaQueryWrapper<MesTaskReportEntity>()
                    .eq(MesTaskReportEntity::getTenantId, tenant).eq(MesTaskReportEntity::getFactoryCode, factory)
                    .eq(MesTaskReportEntity::getTaskCode, task.getCode())
                    .eq(MesTaskReportEntity::getProduceTaskCode, arrange.getProduceTaskCode())
                    .eq(MesTaskReportEntity::getTransferCode, input.getTransferCode())
                    .isNull(MesTaskReportEntity::getRouteReturnId));
            var posted = existing.stream().filter(MesPredecessorPassEvidence::effective).toList();
            if (!posted.isEmpty()) {
                if (includePostedReport) {
                    result.put("travelerReportLimit", "0");
                    result.put("quantityBlockReason", "该卡已通过当前工序");
                    result.putAll(postedCardDetails(posted));
                    if (!context.predecessors().isEmpty()) {
                        // 当前卡账可随上游放行变化；缺账时仍可查已经发生的报工。
                        try {
                            var balance = stationTravelerBalance(arrange, context.predecessors(), input.getTransferCode());
                            result.put("travelerPostedBalance", balance.difference().stripTrailingZeros().toPlainString());
                        } catch (CheckedException problem) {
                            result.put("postedBalanceNote", problem.getMessage());
                        }
                    }
                    return result;
                }
                String origin = posted.size() == 1 && StrUtil.isNotBlank(posted.get(0).getArrangeCode())
                        ? "，报工派工单 " + posted.get(0).getArrangeCode() : "";
                String remaining = context.predecessors().isEmpty() ? ""
                        : "，账面差额 " + stationTravelerBalance(arrange, context.predecessors(), input.getTransferCode())
                                .difference().stripTrailingZeros().toPlainString();
                throw new CheckedException("该卡已通过当前工序" + origin + remaining + "，请核对原报工记录");
            }
        }
        String stateReason = reportStateBlockReason(arrange, task, context.current(), approvedReturn);
        if (stateReason != null) {
            result.put("travelerReportLimit", "0");
            result.put("quantityBlockReason", stateReason);
            return result;
        }
        if (!approvedReturn) {
            BigDecimal available = stationTravelerBalance(arrange, context.predecessors(), input.getTransferCode()).available();
            if (available != null) {
                result.put("travelerAvailableQuantity", available.stripTrailingZeros().toPlainString());
            }
            var limit = reportLimit(contract, available, "本卡在当前工序已无可报量");
            result.put("travelerReportLimit", limit.quantity());
            if (limit.blockReason() != null) {
                result.put("quantityBlockReason", limit.blockReason());
            }
        }
        return result;
    }

    /** 本人工站派工解析实际扫描值，委外选择据规范码过滤，原批准退回按自身轮次执行。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, String> stationSerialPreview(String arrangeCode, String submitted, String reportMode) {
        if (!ReportModeEnum.ONE_CODE.getCode().equals(reportMode)
                && !ReportModeEnum.PACKAGE_ONE_CODE.getCode().equals(reportMode)) {
            throw new CheckedException("请选择单件码或包装逐件派工");
        }
        if (StrUtil.isBlank(submitted) || submitted.length() > 200) {
            throw new CheckedException("请扫描有效的单件码");
        }
        var mode = ReportModeEnum.fromCode(reportMode);
        var dispatch = reportDispatch(arrangeCode, null, mode, MesReportChannelEnum.STATION, false);
        String scanned = submitted.trim();
        identifierBindings.assertOrdinaryScanAllowed(scanned);
        var input = new MesTaskReportVO();
        input.setTransferCode(scanned);
        identifierMappingService.resolve(dispatch.arrange(), dispatch.order(), mode, input);
        routeReturnCoordinator.previewExecution(input, dispatch.arrange(), dispatch.order(), mode);
        return Map.of("arrangeCode", dispatch.arrange().getCode(), "submittedIdentifier", scanned,
                "canonicalIdentifier", input.getTransferCode(), "executionKind", input.getExecutionKind());
    }

    /** 工站扫码按规范卡核委外余量，同时保留普通前序和首绑数量。 */
    private MesTravelerQuantityService.NodeBalance stationTravelerBalance(MesTaskArrangeEntity arrange,
            List<MesProduceTaskEntity> predecessors, String canonical) {
        BigDecimal physical = outsourceReportInput.available(arrange, ReportModeEnum.TRANSFER_CARD, predecessors, canonical);
        var nativePredecessors = physical == null ? predecessors : outsourceReportInput.ordinaryPredecessors(predecessors);
        return travelerQuantities.balance(arrange, nativePredecessors, canonical, physical);
    }

    /**
     * 仅核所选派工的一张卡，沿操作员当前终端的授权和映射解析。时间来源查询会取共享行锁，
     * 沿正式报工的派工、工单锁顺序稳定本次来源。轮次与暂停查询函数均要求 READ COMMITTED。
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public MesTravelerTimingDTO travelerTiming(String arrangeCode, String submitted, MesReportChannelEnum channel) {
        var scan = resolveTraveler(arrangeCode, submitted, channel, true);
        return timingGuard.travelerWindows(scan.arrange(), submitted.trim(), scan.resolved());
    }

    /** 核量与核时均须归属当前组织内的本人派工。提交码经同一规则解析成规范流转卡和实际加工轮次。 */
    private TravelerScan resolveTraveler(String arrangeCode, String submitted, MesReportChannelEnum channel,
            boolean lockForTiming) {
        if (StrUtil.isBlank(submitted)) {
            throw new CheckedException("请选择本人派工并扫描流转卡");
        }
        var dispatch = reportDispatch(arrangeCode, null, ReportModeEnum.TRANSFER_CARD, channel, lockForTiming);
        var arrange = dispatch.arrange();
        var task = dispatch.order();
        String scanned = submitted.trim();
        identifierBindings.assertOrdinaryScanAllowed(scanned);
        var input = new MesTaskReportVO();
        input.setTransferCode(scanned);
        identifierMappingService.resolve(arrange, task, ReportModeEnum.TRANSFER_CARD, input);
        routeReturnCoordinator.previewExecution(input, arrange, task, ReportModeEnum.TRANSFER_CARD);
        return new TravelerScan(arrange, task, dispatch.contract(), input);
    }

    /** 工站或 PDA 在选择本人派工后即可检查来源任务和时限，无需发起报工。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public MesTravelerTimingDTO.Configuration travelerConfiguration(String arrangeCode, MesReportChannelEnum channel) {
        var dispatch = reportDispatch(arrangeCode, null, ReportModeEnum.TRANSFER_CARD, channel, true);
        return timingGuard.frozenConfiguration(dispatch.arrange(), dispatch.order());
    }

    /** 本人从工站或移动派工详情查看数量工序的时间窗口；设备触发的派工也可核时。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public MesQuantityTimingDTO quantityTiming(Long arrangeId, String arrangeCode, MesReportChannelEnum channel) {
        if (arrangeId == null || arrangeId <= 0) {
            throw new CheckedException("请选择有效的数量派工");
        }
        var dispatch = reportDispatch(arrangeCode, arrangeId, ReportModeEnum.QUANTITY, channel, true);
        return timingGuard.quantityWindows(dispatch.arrange());
    }

    /** 先按实际工厂、当前人员以及冻结终端权限取得同一派工与原工单。 */
    private ReportDispatch reportDispatch(String arrangeCode, Long arrangeId, ReportModeEnum mode,
            MesReportChannelEnum channel, boolean lockForTiming) {
        String modeLabel = mode.getName();
        String factory = factoryAccess.require("read");
        Long tenant = TenantContextHolder.getTenantId();
        MomUser actor = SecurityUtils.getUser();
        if (actor == null || StrUtil.isBlank(actor.getUsername())
                || StrUtil.isBlank(arrangeCode)) {
            throw new CheckedException("请选择本人" + modeLabel + "派工");
        }
        var arrange = arrangeService.getOne(new LambdaQueryWrapper<MesTaskArrangeEntity>()
                .eq(MesTaskArrangeEntity::getTenantId, tenant).eq(MesTaskArrangeEntity::getFactoryCode, factory)
                .eq(arrangeId != null, MesTaskArrangeEntity::getId, arrangeId)
                .eq(MesTaskArrangeEntity::getCode, arrangeCode).last(lockForTiming, "FOR SHARE"));
        if (arrange == null || !split(arrange.getWorkerCode()).contains(actor.getUsername())
                || ReportModeEnum.fromCodes(arrange.getReportMode(), arrange.getRouteType()) != mode) {
            throw new CheckedException("当前工厂未找到本人" + modeLabel + "派工");
        }
        var task = taskService.getOne(new LambdaQueryWrapper<MesTaskEntity>()
                .eq(MesTaskEntity::getTenantId, tenant).eq(MesTaskEntity::getFactoryCode, factory)
                .eq(MesTaskEntity::getCode, arrange.getTaskCode()).last(lockForTiming, "FOR SHARE"));
        if (task == null) {
            throw new CheckedException("派工所属工单不存在");
        }
        var contract = executionTemplateService.contract(arrange);
        boolean mobile = channel == MesReportChannelEnum.MOBILE;
        boolean channelAllowed = mobile ? Boolean.TRUE.equals(contract.getMobileAllowed())
                : Boolean.TRUE.equals(contract.getStationAllowed());
        if (!channelAllowed) {
            throw new CheckedException(mobile ? "该派工未开放移动端" : "该派工未开放工站");
        }
        // 逐标识核对沿用人工报工入口；普通数量核时只读取原派工。
        if (!MesOutsourceReportInput.quantityMode(mode) && !contract.getAllowedTriggers().contains("MANUAL")) {
            throw new CheckedException(mobile ? "该派工未开放移动端人工报工" : "该派工未开放工站人工报工");
        }
        if (!"NONE".equals(contract.getIdentifierNodePolicy().getAction())) {
            throw new CheckedException("动态换码工序请在对应派工的双码实例入口核对");
        }
        return new ReportDispatch(arrange, task, contract);
    }

    private record ReportDispatch(MesTaskArrangeEntity arrange, MesTaskEntity order, MesExecutionContractDTO contract) {
    }

    /** 已按终端权限、人员、工单和标识核实的一次扫码。 */
    private record TravelerScan(MesTaskArrangeEntity arrange, MesTaskEntity order, MesExecutionContractDTO contract,
            MesTaskReportVO resolved) {
    }

    /** 两端共用的普通流转卡原件，原报数与纠正后的有效数分别返回，历史多笔不选末笔。 */
    private Map<String, String> postedCardDetails(List<MesTaskReportEntity> posted) {
        if (posted.size() != 1) {
            return Map.of("postedReportNote", "本工序有多笔有效报工，请在工单的流转卡过站记录逐笔核对");
        }
        var report = posted.get(0);
        Map<String, String> details = new LinkedHashMap<>();
        details.put("postedReportId", report.getId().toString());
        details.put("postedArrangeCode", report.getArrangeCode());
        if (report.getReportNum() != null) {
            details.put("postedQuantity", report.getReportNum().stripTrailingZeros().toPlainString());
        }
        // effective() 已排除零有效量和已冲销记录，历史有效量为空时沿用原报数。
        var effective = Objects.requireNonNullElse(report.getEffectiveReportNum(), report.getReportNum());
        details.put("postedEffectiveQuantity", effective.stripTrailingZeros().toPlainString());
        details.put("postedUnit", report.getReportUnit());
        return details;
    }

    /** 读取扫码时的派工、工单和实际工序状态。已过站原件仍可查账，状态拦截只作用于新报工。 */
    private String reportStateBlockReason(MesTaskArrangeEntity arrange, MesTaskEntity task,
            MesProduceTaskEntity process, boolean approvedReturn) {
        try {
            MesReportParentStateGuard.validateDispatch(arrange, approvedReturn);
            MesReportParentStateGuard.validate(arrange, task, process, approvedReturn);
            return null;
        } catch (CheckedException error) {
            return error.getMessage();
        }
    }

    /** 单次合格报工可提交的最大十进制数量；无合法数量时给出现场可读原因。 */
    private record ReportLimit(String quantity, String blockReason) {
    }

    /**
     * 将前序交接量或卡余额与冻结模板的派工余额、单次上限取交集。首序无上游限制。
     * 只向下取整预览上限，禁止舍入操作员实点数量；整单模式必须能精确报完派工余额。
     */
    private static ReportLimit reportLimit(MesExecutionContractDTO contract, BigDecimal available, String emptyReason) {
        BigDecimal remaining = contract.getRemainingQuantity();
        if (remaining == null) {
            throw new CheckedException("派工缺少剩余数量，请重新核对派工");
        }
        if (remaining.signum() <= 0) {
            return new ReportLimit("0", "派工已无可报量");
        }
        if (available != null && available.signum() <= 0) {
            return new ReportLimit("0", emptyReason);
        }
        BigDecimal upper = remaining.min(MAX_REPORT_QUANTITY);
        if (available != null) {
            upper = upper.min(available);
        }
        if (contract.getMaxSingleQuantity() != null) {
            upper = upper.min(contract.getMaxSingleQuantity());
        }
        boolean whole = Boolean.TRUE.equals(contract.getWholeFinalOutput());
        upper = upper.setScale(whole ? 0 : MAX_REPORT_QUANTITY.scale(), RoundingMode.DOWN);
        if (!Boolean.TRUE.equals(contract.getPartialReportAllowed()) && upper.compareTo(remaining) < 0) {
            return new ReportLimit("0", "本次可报量不足以一次报完当前派工");
        }
        if (upper.signum() <= 0) {
            return new ReportLimit("0", whole ? "末道可报量不足一整件" : "可报量不足最小报工单位 0.000001");
        }
        return new ReportLimit(upper.stripTrailingZeros().toPlainString(), null);
    }

    /**
     * 返回履历查询应覆盖的规范码。除当前有效映射外，同时从历史报工的原始扫码字段
     * 反查已经退役的映射，保证映射生命周期变化后仍能查到原过站证据。
     */
    public List<String> historyTransferCodes(String submittedIdentifier) {
        String identifier = StrUtil.blankToDefault(submittedIdentifier, "").trim();
        if (identifier.isEmpty()) {
            throw new CheckedException("生产标识不能为空");
        }
        String factory = factoryAccess.require("read");
        LinkedHashSet<String> codes = new LinkedHashSet<>(
                identifierMappingService.findCanonicalCandidates(identifier));
        codes.addAll(identifierBindings.historyCanonicalIdentifiers(identifier));
        reportService.list(new LambdaQueryWrapper<MesTaskReportEntity>()
                        .eq(MesTaskReportEntity::getTenantId, TenantContextHolder.getTenantId())
                        .eq(MesTaskReportEntity::getFactoryCode, factory)
                        .eq(MesTaskReportEntity::getSubmittedIdentifier, identifier))
                .stream().map(MesTaskReportEntity::getTransferCode)
                .filter(StrUtil::isNotBlank).forEach(codes::add);
        return List.copyOf(codes);
    }

    private BigDecimal defaultQuantity(MesTaskArrangeEntity arrange) {
        try {
            ReportModeEnum mode = ReportModeEnum.fromCodes(arrange.getReportMode(), arrange.getRouteType());
            if (mode == ReportModeEnum.ONE_CODE || mode == ReportModeEnum.PACKAGE_ONE_CODE) {
                return BigDecimal.ONE;
            }
        } catch (IllegalArgumentException ignored) {
            // 旧异常配置仍返回空数量，由正式报工接口明确拒绝，不在查询阶段伪造口径。
        }
        return null;
    }

    private boolean isScannableMode(MesTaskArrangeEntity arrange) {
        try {
            ReportModeEnum mode = ReportModeEnum.fromCodes(arrange.getReportMode(), arrange.getRouteType());
            return mode == ReportModeEnum.ONE_CODE || mode == ReportModeEnum.TRANSFER_CARD
                    || mode == ReportModeEnum.PACKAGE_ONE_CODE || mode == ReportModeEnum.PACKAGE_QUANTITY;
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private String nodeLabel(MesProduceTaskEntity task) {
        return (task.getSourceRouteNodeCode() == null ? "旧工序" : task.getSourceRouteNodeCode())
                + "/" + task.getRouteCode() + "[" + task.getCode() + "]";
    }

    private List<String> split(String csv) {
        if (StrUtil.isBlank(csv)) {
            return Collections.emptyList();
        }
        return Arrays.stream(csv.split(",")).map(String::trim).filter(StrUtil::isNotBlank).distinct().toList();
    }
}
