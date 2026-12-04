package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.enums.ReportModeEnum;
import com.kitex.mom.mes.mapper.MesOutsourceLocalSerialMapper.Input;
import com.kitex.mom.mes.mapper.MesPanelChildContinuationMapper.Source;
import com.kitex.mom.mes.mapper.MesTaskReportMapper;
import com.kitex.mom.mes.util.MesPredecessorPassEvidence;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 新报工的实际节点、前序数量及逐标识前序校验。调用者负责持有原工单/派工事务锁；成功原号先恢复而不重判。
 * 不是持久实体CRUD服务，不管理过站、库存、数量或批准退回的生命周期。
 */
@Component
@RequiredArgsConstructor
public class MesReportNodeGate {
    private final MesExecutionNodeReader nodes;
    private final MesTaskReportMapper reports;
    private final MesPredecessorReportQuantity predecessorQuantity;
    private final MesPanelChildContinuation panelChildren;
    private final MesOutsourceReportInput outsource;
    private final MesOutsourceLocalSerialInput localSerial;

    /** 按冻结节点校验新报工数量或规范标识，批准的退回轮次单独执行原退回规则。 */
    public MesExecutionNodeReader.NodeContext validate(MesTaskArrangeEntity arrange, ReportModeEnum mode,
            String identifier, boolean approvedReturn, BigDecimal requested) {
        return validate(arrange, mode, identifier, identifier, approvedReturn, requested, false, null, null).context();
    }

    /**
     * 新良品按实际工序校验拆板及委外原件；仅被原件证明覆盖的直接前序走对应实物规则。
     */
    ReportCheck validateGood(MesTaskArrangeEntity arrange, ReportModeEnum mode, String identifier,
            String submitted, boolean approvedReturn, BigDecimal requested, String outsourceSourcesJson) {
        return validate(arrange, mode, identifier, submitted, approvedReturn, requested, true, outsourceSourcesJson, null);
    }

    /** 新直接不良与良品共用实际前序和委外份额校验；拆板需先走其原续站规则。 */
    ReportCheck validateNg(MesTaskArrangeEntity arrange, ReportModeEnum mode, String identifier,
            BigDecimal requested, String outsourceSourcesJson, Long expectedLocalReceiptId) {
        return validate(arrange, mode, identifier, identifier, false, requested, false,
                outsourceSourcesJson, expectedLocalReceiptId);
    }

    /** 在原工单事务锁内核真实直接前序，保留其他前序放行量和逐标识原凭证。 */
    private ReportCheck validate(MesTaskArrangeEntity arrange, ReportModeEnum mode, String identifier,
            String submitted, boolean approvedReturn, BigDecimal requested, boolean goodReport,
            String outsourceSourcesJson, Long expectedLocalReceiptId) {
        var context = nodes.read(arrange);
        if (mode != ReportModeEnum.fromCodes(arrange.getReportMode(), arrange.getRouteType())) {
            throw new CheckedException("报工对象模式与原实际派工不一致");
        }
        var child = panelChildren.forReport(arrange, submitted, identifier);
        Source firstPass = panelChildren.firstPass(child, arrange, context.current(), context.predecessors(),
                mode, approvedReturn, goodReport);
        var outsourcePlan = outsource.prepare(arrange, mode, context.predecessors(), requested,
                identifier, outsourceSourcesJson, approvedReturn);
        var continuation = localSerial.prepare(arrange, mode, identifier, requested, approvedReturn);
        if (!goodReport) {
            if (continuation.required() && (expectedLocalReceiptId == null
                    || !Objects.equals(expectedLocalReceiptId, continuation.receiptId()))) {
                throw new CheckedException("请从生产不良隔离入口扫描并确认本派工的同一原签收");
            }
            if (!continuation.required() && expectedLocalReceiptId != null) {
                throw new CheckedException("所选本地签收与当前实际派工或规范码不一致");
            }
        }
        if (continuation.required() && (outsourcePlan != null || firstPass != null)) {
            throw new CheckedException("本件同时存在多个实物来源，请核对原签收和在制实物");
        }
        ReportCheck result = new ReportCheck(context, firstPass, outsourcePlan, continuation);
        // 退回下一站/轮次已由原批准协调器办理，不能用普通首轮历史前序替它放行。
        if (approvedReturn) {
            return result;
        }
        var quantityContext = new MesExecutionNodeReader.NodeContext(context.current(), result.nativePredecessors());
        predecessorQuantity.requireAvailable(mode, quantityContext, requested);
        if (!Set.of(ReportModeEnum.ONE_CODE, ReportModeEnum.PACKAGE_ONE_CODE,
                ReportModeEnum.TRANSFER_CARD).contains(mode)) {
            return result;
        }
        if (identifier == null || identifier.isBlank()) {
            throw new CheckedException("逐标识报工缺少规范生产标识");
        }
        var expected = panelChildren.remainingPredecessors(result.nativePredecessors(), firstPass);
        if (expected.isEmpty()) {
            return result;
        }
        var actual = reports.selectList(new LambdaQueryWrapper<MesTaskReportEntity>()
                .eq(MesTaskReportEntity::getTenantId, arrange.getTenantId())
                .eq(MesTaskReportEntity::getFactoryCode, arrange.getFactoryCode())
                .eq(MesTaskReportEntity::getTaskCode, arrange.getTaskCode())
                .eq(MesTaskReportEntity::getTransferCode, identifier)
                .in(MesTaskReportEntity::getProduceTaskCode, expected.stream()
                        .map(MesProduceTaskEntity::getCode).toList())
                .isNull(MesTaskReportEntity::getRouteReturnId));
        var missing = MesPredecessorPassEvidence.missing(expected, actual, identifier);
        if (!missing.isEmpty()) {
            throw new CheckedException("标识尚未通过全部实际前序节点：" + missing.stream()
                    .map(row -> (row.getSourceRouteNodeCode() == null ? "旧工序" : row.getSourceRouteNodeCode())
                            + "/" + row.getRouteCode() + "[" + row.getCode() + "]")
                    .collect(Collectors.joining("、")));
        }
        return result;
    }

    /**
     * @param context 原工单的真实工序及直接前序
     * @param firstPanelPass 需要同事务消费的子板来源；普通过站为空
     * @param outsourcePlan 需要同事务扣减的委外签收原件；无委外实物来源时为空
     * @param localSerial 本件从前序实际转运签收的唯一来源；普通报工无需该原件
     */
    record ReportCheck(MesExecutionNodeReader.NodeContext context, Source firstPanelPass,
                       MesOutsourceReportInput.Plan outsourcePlan, Input localSerial) {

        /** 只移除已有本次实物签收凭证的委外前序。普通节点保留原放行及逐标识检查。 */
        List<MesProduceTaskEntity> nativePredecessors() {
            if (outsourcePlan == null) {
                return context.predecessors();
            }
            return context.predecessors().stream()
                    .filter(node -> !outsourcePlan.predecessorCodes().contains(node.getCode())).toList();
        }

        /** 扣减前同卡分配量，普通流转卡仍沿原余额计算。 */
        BigDecimal outsourceTravelerAvailable() {
            return outsourcePlan == null ? null : outsourcePlan.travelerAvailable();
        }
    }
}
