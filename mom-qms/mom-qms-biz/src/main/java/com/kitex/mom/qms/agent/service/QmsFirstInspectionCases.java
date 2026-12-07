package com.kitex.mom.qms.agent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.qms.agent.dto.QmsFirstInspectionCasesPage;
import com.kitex.mom.qms.agent.dto.QmsFirstInspectionReworks;
import com.kitex.mom.qms.entity.QmsBadInfoEntity;
import com.kitex.mom.qms.entity.QmsInspectionProcedureTaskEntity;
import com.kitex.mom.qms.enums.ProcedureLabelTypeEnum;
import com.kitex.mom.qms.mapper.QmsBadInfoMapper;
import com.kitex.mom.qms.mapper.QmsInspectionProcedureTaskMapper;
import com.kitex.mom.qms.service.impl.QmsInspectionHistorySupport;
import com.kitex.mom.qms.service.impl.QmsInspectionTraceService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 开工准备和 QMS 原单共用的首检处置查询，保留过程检验和不合格品单的正式来源关系。 */
@Service
@RequiredArgsConstructor
public class QmsFirstInspectionCases {

    private final QmsInspectionHistorySupport access;
    private final QmsInspectionTraceService trace;
    private final QmsInspectionProcedureTaskMapper inspections;
    private final QmsBadInfoMapper cases;

    /**
     * 在同一快照核对 MES 报检来源，再按任务主键逐页读取同源 NCR。
     * caseId 用于原业务精确定位。无案件返回空页，来源不符或批次矛盾须回原单核对。
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public QmsFirstInspectionCasesPage read(Long taskId, String factoryCode, String workOrder, String operation,
                                       String requestId, Long caseId, int current, int size) {
        if (taskId == null || taskId <= 0 || (caseId != null && caseId <= 0) || current < 1 || size < 1 || size > 100) {
            throw new CheckedException("首检任务、处置单号或页码无效");
        }
        String factory = requireFactory(factoryCode, access.requireRead());
        Long tenant = TenantContextHolder.getTenantId();
        var task = requireOriginal(tenant, factory, taskId, workOrder, operation, requestId);
        var scope = new LambdaQueryWrapper<QmsBadInfoEntity>()
                .eq(QmsBadInfoEntity::getTenantId, tenant)
                .eq(QmsBadInfoEntity::getFactoryCode, factory)
                .eq(QmsBadInfoEntity::getResourceType, "PROCEDURE")
                .eq(QmsBadInfoEntity::getResourceTaskId, taskId)
                .eq(caseId != null, QmsBadInfoEntity::getId, caseId)
                .orderByDesc(QmsBadInfoEntity::getId);
        Page<QmsBadInfoEntity> result = cases.selectPage(new Page<>(current, size), scope);
        for (var ncr : result.getRecords()) {
            if (!Objects.equals(ncr.getMatCode(), task.getMatCode()) || !Objects.equals(ncr.getBatchNo(), task.getBatchNo())) {
                throw new CheckedException("不合格品单的物料或批次与原首检不一致，请在 QMS 核对");
            }
        }
        if (caseId != null && result.getTotal() != 1) {
            throw new CheckedException("所选不合格品单与原首检不一致");
        }
        var rows = result.getRecords().stream().map(QmsFirstInspectionCasesPage.Item::from).toList();
        return new QmsFirstInspectionCasesPage(tenant.toString(), factory, taskId.toString(), workOrder, operation,
                requestId, LocalDateTime.now(), current, result.getTotal(), rows);
    }

    /** 首检的每笔返工分别核对轮次、复检任务及结果同步。同批次的其他报检和后续轮次不能冒充原首检。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public QmsFirstInspectionReworks reworks(Long taskId, String factoryCode, String workOrder,
            String operation, String requestId) {
        // 流转服务先核 MDM 实际授权，并在当前快照验证每条父子关系、返工数量和原处置记录。
        var graph = trace.inCurrentTransaction("PROCEDURE", taskId);
        String factory = requireFactory(factoryCode, graph.factoryCode());
        requireOriginal(graph.tenantId(), factory, taskId, workOrder, operation, requestId);
        if (!Objects.equals(graph.rootTaskId(), taskId)) {
            throw new CheckedException("复检任务不能作为原派工首检");
        }
        var nodes = graph.nodes().stream().collect(Collectors.toMap(QmsInspectionTraceService.Node::id, Function.identity()));
        var rows = graph.reworks().stream().map(order -> reworkRow(order, nodes)).toList();
        return new QmsFirstInspectionReworks(graph.tenantId().toString(), factory, taskId.toString(),
                workOrder, operation, requestId, rows);
    }

    private static QmsFirstInspectionReworks.Item reworkRow(QmsInspectionTraceService.Rework order,
            Map<Long, QmsInspectionTraceService.Node> nodes) {
        var child = order.childTaskId() == null ? null : nodes.get(order.childTaskId());
        return new QmsFirstInspectionReworks.Item(order.id().toString(), nodes.get(order.parentTaskId()).round() + 1,
                order.parentTaskId().toString(), order.requestId(), order.mesTaskCode(), order.quantity(), order.status(),
                order.reinspectionStatus(), child == null ? null : child.id().toString(),
                child == null ? null : child.status(), child == null ? null : child.result());
    }

    private static String requireFactory(String requested, String actual) {
        if (!Objects.equals(requested, actual)) {
            throw new CheckedException("所选首检与当前工厂不一致");
        }
        return actual;
    }

    /** 工单和批号可能重复，以当前组织、工序、报检请求及 FIRST 任务共同确定原单。 */
    private QmsInspectionProcedureTaskEntity requireOriginal(Long tenant, String factory, Long taskId,
            String workOrder, String operation, String requestId) {
        var task = inspections.selectOne(new LambdaQueryWrapper<QmsInspectionProcedureTaskEntity>()
                .select(QmsInspectionProcedureTaskEntity::getId, QmsInspectionProcedureTaskEntity::getMatCode,
                        QmsInspectionProcedureTaskEntity::getBatchNo)
                .eq(QmsInspectionProcedureTaskEntity::getTenantId, tenant)
                .eq(QmsInspectionProcedureTaskEntity::getFactoryCode, factory)
                .eq(QmsInspectionProcedureTaskEntity::getId, taskId)
                .eq(QmsInspectionProcedureTaskEntity::getOrderNo, workOrder)
                .eq(QmsInspectionProcedureTaskEntity::getSourceTaskCode, operation)
                .eq(QmsInspectionProcedureTaskEntity::getSourceRequestId, requestId)
                .eq(QmsInspectionProcedureTaskEntity::getLabelType, ProcedureLabelTypeEnum.FIRST.name()));
        if (task == null) {
            throw new CheckedException("当前工厂无法核对该工单的原首检任务");
        }
        return task;
    }
}
