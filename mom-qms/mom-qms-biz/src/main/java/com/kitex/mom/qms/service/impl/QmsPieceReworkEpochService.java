package com.kitex.mom.qms.service.impl;

import static com.kitex.mom.qms.service.impl.QmsInspectionEvidenceChecks.require;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.qms.dto.inspection.InspectionProcedureCreateParam;
import com.kitex.mom.qms.dto.inspection.QmsPieceReworkEpochDTO;
import com.kitex.mom.qms.dto.inspection.QmsPieceReworkEpochDTO.Command;
import com.kitex.mom.qms.dto.inspection.QmsPieceReworkEpochDTO.Receipt;
import com.kitex.mom.qms.mapper.QmsPieceReworkEpochMapper;
import com.kitex.mom.qms.service.InspectionProcedureTaskService;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;

/** 收取已撤回原尝试后同件再次完工的正式原件，创建新的工序复检。 */
@Service
@RequiredArgsConstructor
public class QmsPieceReworkEpochService {

    private final QmsInspectionHistorySupport access;
    private final QmsPieceReworkEpochMapper ledger;
    private final InspectionProcedureTaskService inspections;
    private final ObjectMapper json;

    /**
     * MES 待发原件、原撤回和源物料的权威验证与建单在一次 QMS 事务完成。
     * 相同请求回读原收件，使用过的完工版本不能另建复检。
     */
    @Transactional(rollbackFor = Exception.class)
    public Receipt receive(Command command) {
        validate(command);
        long report = positiveId(command.reportId());
        long outbox = positiveId(command.completionOutboxId());
        String factory = access.requireScope();
        long tenant = TenantContextHolder.getTenantId();
        require(ledger.installed(), "逐件返工新完工收件目录未就绪");
        String raw = ledger.prepare(tenant, factory, IdWorker.getId(), report, outbox, command);
        require(raw != null, "未取得新复检收件准备结果");
        try {
            var prepared = json.readTree(raw);
            if ("RECEIVED".equals(prepared.path("phase").asText())) {
                return verified(json.treeToValue(prepared, Receipt.class), command);
            }
            require("PREPARED".equals(prepared.path("phase").asText())
                    && command.completionRequestId().equals(prepared.path("completionRequestId").asText()),
                    "逐件返工新复检尚未获得正式来源");
            var source = json.treeToValue(prepared.path("inspectionBasis"), InspectionBasis.class);
            require(source != null && source.standardId() != null && source.standardId() > 0,
                    "原工序复检缺少冻结标准");
            Long child = inspections.create(new InspectionProcedureCreateParam()
                    .setSourceRequestId(QmsPieceReworkEpochDTO.SOURCE_PREFIX + command.completionRequestId())
                    .setSourceTaskCode(command.mesProduceTaskCode())
                    .setTaskCode(command.mesProduceTaskCode())
                    .setMatCode(source.matCode())
                    .setMatName(source.matName())
                    .setMatSpec(source.matSpec())
                    .setStandardId(source.standardId())
                    .setBatchNo(source.batchNo())
                    .setDeptCode(source.deptCode())
                    .setLabelType(source.labelType())
                    .setProcessCode(command.processCode())
                    .setProcessName(command.processName())
                    .setOrderNo(command.mesTaskCode())
                    .setNum(1)
                    .setInspectionNum(source.requestedCount()));
            require(child != null && child > 0, "新复检任务没有返回实际 ID");
            return verified(json.readValue(
                    ledger.finish(tenant, factory, command.completionRequestId(), child), Receipt.class), command);
        } catch (JsonProcessingException invalid) {
            throw new CheckedException("新复检收件原文无法核对", invalid);
        }
    }

    private static Receipt verified(Receipt receipt, Command command) {
        require(receipt != null && "RECEIVED".equals(receipt.phase())
                && Objects.equals(receipt.caseRequestId(), command.caseRequestId())
                && Objects.equals(receipt.completionRequestId(), command.completionRequestId())
                && receipt.completionVersion() == command.completionVersion()
                && Objects.equals(receipt.completionFingerprint(), command.completionFingerprint()),
                "新复检收件与原请求不一致");
        positiveId(receipt.receiptId());
        positiveId(receipt.inspectionId());
        return receipt;
    }

    private static void validate(Command command) {
        require(command != null && command.completionVersion() > 0 && command.reportId() != null
                && (QmsPieceReworkEpochDTO.REQUEST_PREFIX + command.reportId() + ":V" + command.completionVersion())
                        .equals(command.completionRequestId())
                && text(command.caseRequestId(), 100) && text(command.mesTaskCode(), 100)
                && text(command.mesProduceTaskCode(), 100) && text(command.processCode(), 100)
                && (command.processName() == null || command.processName().length() <= 1000)
                && command.completionFingerprint() != null
                && command.completionFingerprint().matches("[0-9a-f]{64}"),
                "逐件返工新完工的版本、来源或原件不完整");
    }

    private static boolean text(String value, int length) {
        return value != null && !value.isBlank() && value.length() <= length && value.equals(value.strip());
    }

    private static long positiveId(String value) {
        require(value != null && value.matches("[1-9][0-9]{0,18}"), "逐件返工新完工 ID 无效");
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException invalid) {
            throw new CheckedException("逐件返工新完工 ID 超出支持范围");
        }
    }

    /** 原复检创建时冻结的材料、标准与抽样命令，用于建立独立复检。 */
    private record InspectionBasis(
            String matCode, String matName, String matSpec, String batchNo, Long standardId,
            Integer requestedCount, String labelType, String deptCode) {}
}
