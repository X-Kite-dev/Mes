package com.kitex.mom.qms.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.qms.dto.inspection.QmsPieceReworkWithdrawalDTO.Command;
import com.kitex.mom.qms.dto.inspection.QmsPieceReworkWithdrawalDTO.Receipt;
import com.kitex.mom.qms.mapper.QmsPieceReworkWithdrawalMapper;
import com.kitex.mom.qms.service.InspectionProcedureTaskService;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;

/** 落实已批准的逐件返工复检撤回，关联正式作废记录与原完工收件。 */
@Service
@RequiredArgsConstructor
public class QmsPieceReworkWithdrawalService {

    private final QmsInspectionHistorySupport access;
    private final QmsPieceReworkWithdrawalMapper ledger;
    private final InspectionProcedureTaskService inspections;
    private final ObjectMapper json;

    /**
     * 在当前实际工厂执行或重放 MES 已批准的撤回。
     *
     * @param command 冻结的原撤回命令，重试使用相同请求号及审批依据
     * @return 已完成的 QMS 永久撤回回执
     */
    @Transactional(rollbackFor = Exception.class)
    public Receipt withdraw(Command command) {
        validate(command);
        long approvalId = positiveId(command.approvalId());
        long completionId = positiveId(command.completionReceiptId());
        String factory = access.requireWrite();
        long tenant = TenantContextHolder.getTenantId();
        var operator = SecurityUtils.getUser();
        String account = SecurityUtils.getAuthentication().getName();

        // 权威审批与实名人员在数据库准备函数中核验，权限不取自传入命令。
        Receipt prepared = parse(ledger.prepare(
                tenant, factory, command.caseRequestId(), completionId, command.requestId(),
                approvalId, command.approvalFingerprint(), operator.getId(), account, command.reason()), command);
        if ("WITHDRAWN".equals(prepared.phase())) {
            return completed(prepared);
        }
        require("PREPARED".equals(prepared.phase()), "复检撤回未取得作废资格");

        // 准备步骤已在本事务锁定实际复检任务。使用正式作废服务生成历史与不可变事件。
        inspections.canceledPieceRework(positiveId(prepared.inspectionId()), command.reason());
        return completed(parse(ledger.finish(tenant, factory, command.requestId()), command));
    }

    private static void validate(Command command) {
        require(command != null
                && command.requestId() != null && command.requestId().matches("[A-Za-z0-9_-]{16,120}")
                && exactText(command.caseRequestId(), 100)
                && fingerprint(command.approvalFingerprint())
                && exactText(command.reason(), 300), "逐件返工复检撤回命令不完整");
    }

    private Receipt parse(String raw, Command command) {
        require(raw != null, "QMS 未返回逐件返工复检撤回事实");
        try {
            Receipt receipt = json.readValue(raw, Receipt.class);
            require(receipt != null
                    && Objects.equals(receipt.requestId(), command.requestId())
                    && Objects.equals(receipt.caseRequestId(), command.caseRequestId())
                    && Objects.equals(receipt.completionReceiptId(), command.completionReceiptId()),
                    "QMS 撤回记录与原命令不一致");
            positiveId(receipt.orderId());
            positiveId(receipt.inspectionId());
            return receipt;
        } catch (JsonProcessingException failure) {
            throw new CheckedException("QMS 撤回回执格式无法核对", failure);
        }
    }

    private static Receipt completed(Receipt receipt) {
        require("WITHDRAWN".equals(receipt.phase())
                && fingerprint(receipt.canceledFingerprint()) && exactText(receipt.completedAt(), 64),
                "正式复检撤回回执不完整");
        positiveId(receipt.canceledHistoryId());
        positiveId(receipt.canceledEventId());
        return receipt;
    }

    private static long positiveId(String value) {
        require(value != null && value.matches("[1-9][0-9]{0,18}"), "复检撤回业务编号无效");
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException failure) {
            throw new CheckedException("复检撤回业务编号超出支持范围");
        }
    }

    private static boolean exactText(String value, int limit) {
        return value != null && !value.isBlank() && value.equals(value.strip()) && value.length() <= limit;
    }

    private static boolean fingerprint(String value) {
        return value != null && value.matches("[0-9a-f]{64}");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new CheckedException(message);
        }
    }
}
