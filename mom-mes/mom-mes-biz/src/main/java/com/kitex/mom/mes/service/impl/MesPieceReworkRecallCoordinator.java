package com.kitex.mom.mes.service.impl;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.mom.mes.dto.MesReportReverseRequestDTO;
import com.kitex.mom.mes.entity.MesReportReverseRequestEntity;
import com.kitex.mom.mes.service.MesReportReverseRequestService;
import com.kitex.mom.plan.dto.PlanPieceReworkRecallDTO;
import com.kitex.mom.plan.feign.RemotePlnPieceReworkRecallService;
import com.kitex.mom.qms.api.feign.RemoteProcedureService;
import com.kitex.mom.qms.dto.inspection.QmsPieceReworkWithdrawalDTO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;

/** 按原审批号顺序办理 QMS、PLAN，再提交 MES 原库位退件。 */
@Service
@RequiredArgsConstructor
public class MesPieceReworkRecallCoordinator {

    private final MesReportReverseRequestService approvals;
    private final RemoteProcedureService quality;
    private final RemotePlnPieceReworkRecallService plan;

    /**
     * 普通冲销仍由原审批服务处理。逐件完工撤回的三个提交点以冻结原号互为幂等依据。
     *
     * @param command 实际异岗复核命令，未知回执时按相同内容恢复
     * @return MES 原申请的正式复核结果
     */
    @Transactional(propagation = Propagation.NEVER)
    public MesReportReverseRequestEntity review(MesReportReverseRequestDTO.ReviewCommand command) {
        var frozen = approvals.preparePieceRecall(command);
        if (frozen != null) {
            String fingerprint = command.getExpectedEvidenceFingerprint().trim();
            String reason = command.getReason().trim();
            var qualityCommand = new QmsPieceReworkWithdrawalDTO.Command(frozen.requestId(), frozen.approvalId(),
                    frozen.caseRequestId(), frozen.completionReceiptId(), fingerprint, reason);
            QmsPieceReworkWithdrawalDTO.Receipt stopped;
            try {
                stopped = confirmed(quality.withdrawPieceReworkReinspection(qualityCommand), "QMS 原复检撤回");
            } catch (RuntimeException unresolved) {
                try {
                    MesReportReverseRequestEntity refusal = approvals.settlePieceRecallRefusal(command);
                    if (refusal != null) {
                        return refusal;
                    }
                } catch (RuntimeException refusalFailure) {
                    unresolved.addSuppressed(refusalFailure);
                }
                throw unresolved;
            }
            if (!"WITHDRAWN".equals(stopped.phase()) || !Objects.equals(frozen.requestId(), stopped.requestId())
                    || !Objects.equals(frozen.caseRequestId(), stopped.caseRequestId())
                    || !Objects.equals(frozen.completionReceiptId(), stopped.completionReceiptId())
                    || !Objects.equals(frozen.inspectionId(), stopped.inspectionId())
                    || stopped.canceledEventId() == null) {
                throw new CheckedException("QMS 回执与原复检不一致，请沿原审批号核对");
            }

            var planCommand = new PlanPieceReworkRecallDTO.Command(FactoryContextHolder.getFactoryCode(),
                    Long.valueOf(frozen.reportId()), frozen.requestId(), frozen.issueNo(), frozen.planRequestId(),
                    Long.valueOf(frozen.planReceiptId()), Long.valueOf(frozen.approvalId()), fingerprint);
            var posted = confirmed(plan.compensate(planCommand), "PLAN 原完工冲减");
            if (!"COMPENSATED".equals(posted.phase()) || !Objects.equals(frozen.requestId(), posted.requestId())
                    || !Objects.equals(frozen.reportId(), posted.reportId())
                    || !Objects.equals(frozen.issueNo(), posted.issueNo())
                    || !Objects.equals(frozen.planReceiptId(), posted.positiveReceiptId())
                    || !Objects.equals(frozen.planRequestId(), posted.positiveRequestId())
                    || !Objects.equals(stopped.canceledEventId(), posted.qmsCancelEventId())
                    || !"-1".equals(posted.quantityDelta())) {
                throw new CheckedException("PLAN 回执与本件的原来源冲减不一致，请沿原审批号核对");
            }
        }
        return approvals.review(command);
    }

    /** 服务端明确拒绝或网络未知时继续保留 MES 冻结授权和原复核号。 */
    private static <T> T confirmed(R<T> response, String step) {
        if (response == null || !response.isOk() || response.getData() == null) {
            String detail = response == null ? "" : response.getMsg();
            throw new CheckedException(step + "尚未确认，请沿原审批号核对"
                    + (detail == null || detail.isBlank() ? "" : "：" + detail));
        }
        return response.getData();
    }
}
