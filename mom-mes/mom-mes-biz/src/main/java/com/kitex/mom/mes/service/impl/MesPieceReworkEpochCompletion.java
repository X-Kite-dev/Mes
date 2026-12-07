package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.IdUtil;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.mapper.MesPieceReworkEpochMapper;
import com.kitex.mom.qms.api.feign.RemoteQmsReworkService;
import com.kitex.mom.qms.dto.inspection.QmsPieceReworkEpochDTO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.Objects;

import static com.kitex.mom.mes.service.impl.MesReworkCompletionCodec.require;

/** 重报后沿实际工单世代固定新的 QMS 和 PLAN 完工原件，重试始终以原件为准。 */
@Service
@RequiredArgsConstructor
public class MesPieceReworkEpochCompletion {

    private final MesPieceReworkEpochMapper mapper;
    private final MesPieceReworkSuccessorPlan plan;
    private final RemoteQmsReworkService qms;
    private final ObjectMapper json;

    /** 工单已锁定时核对当前世代是否有仍在办理的三域撤回。 */
    void requireNoRecall(MesTaskEntity task, int version) {
        if ("PROCEDURE".equals(task.getSourceInspectionType()) && mapper.recallInstalled()
                && mapper.recallInProgress(task.getTenantId(), task.getFactoryCode(), task.getId(), version)) {
            throw new CheckedException("原完工正在受控撤回，请按原审核请求号核对三域回执");
        }
    }

    /** 新完工须和两域待发同时提交。仅重试时没有冻结原件需要人工核对。 */
    void prepare(MesTaskEntity task, int version, String operation, BigDecimal quantity, boolean retry) {
        require(mapper.installed(), "逐件返工重报完工尚未部署，请完成数据库升级");
        var stored = read(task, version);
        if (stored == null) {
            require(!retry, "本次重报完工缺少原发送凭证，不能重建回传");
            require(quantity != null && BigDecimal.ONE.compareTo(quantity) == 0, "逐件重报完工须为实际一件");
            Long planOutbox = plan.prepare(task, version);
            require(planOutbox != null && planOutbox > 0, "重报完工未取得同事务计划待发原件");
            require(Integer.valueOf(1).equals(mapper.capture(task.getTenantId(), task.getFactoryCode(), task.getId(),
                    version, IdUtil.getSnowflakeNextId(), planOutbox)), "重报完工发送原件未保存");
            stored = current(task, version);
        }
        if (!retry) {
            require(Objects.equals(operation, stored.mesProduceTaskCode()) && quantity != null
                    && BigDecimal.ONE.compareTo(quantity) == 0, "本次完工与已登记的重报工序或原件数量不一致");
        }
    }

    /** 当前工单锁保护版本读回，冻结请求不能被旧回传替换。 */
    QmsPieceReworkEpochDTO.Command current(MesTaskEntity task, int version) {
        require(mapper.installed(), "逐件返工重报完工尚未部署，请完成数据库升级");
        var command = read(task, version);
        require(command != null, "当前重报完工原件缺失，请按原派工核对");
        return command;
    }

    /** 仅接受和本次发送原文、世代、复检身份一致的 QMS 回执。 */
    R<Long> send(QmsPieceReworkEpochDTO.Command command) {
        R<QmsPieceReworkEpochDTO.Receipt> result = qms.completePieceReworkEpoch(command);
        if (result == null || !result.isOk() || result.getData() == null) {
            return R.failed(result == null ? "QMS未返回重报复检回执" : result.getMsg());
        }
        var receipt = result.getData();
        require("RECEIVED".equals(receipt.phase())
                        && Objects.equals(command.caseRequestId(), receipt.caseRequestId())
                        && Objects.equals(command.completionRequestId(), receipt.completionRequestId())
                        && command.completionVersion() == receipt.completionVersion()
                        && Objects.equals(command.completionFingerprint(), receipt.completionFingerprint())
                        && Long.parseLong(receipt.receiptId()) > 0 && Long.parseLong(receipt.inspectionId()) > 0,
                "QMS重报复检回执和本次完工原件不一致，请按原号核对");
        return R.ok(Long.parseLong(receipt.inspectionId()));
    }

    private QmsPieceReworkEpochDTO.Command read(MesTaskEntity task, int version) {
        String raw = mapper.read(task.getTenantId(), task.getFactoryCode(), task.getId(), version);
        if (raw == null) {
            return null;
        }
        try {
            var command = json.readValue(raw, QmsPieceReworkEpochDTO.Command.class);
            require(version > 0 && command.completionVersion() == version
                            && Objects.equals(task.getReworkRequestId(), command.caseRequestId())
                            && Objects.equals(task.getCode(), command.mesTaskCode())
                            && Objects.equals(task.getReworkProcessCode(), command.processCode())
                            && command.completionFingerprint() != null
                            && command.completionFingerprint().matches("[0-9a-f]{64}")
                            && Long.parseLong(command.reportId()) > 0 && Long.parseLong(command.completionOutboxId()) > 0
                            && ("PIECE-RW-FINISH:" + command.reportId() + ":V" + version)
                                    .equals(command.completionRequestId()),
                    "重报完工原件与实际工单或世代不一致");
            return command;
        } catch (JsonProcessingException | IllegalArgumentException invalid) {
            throw new CheckedException("重报完工原件格式不一致，请核对原记录", invalid);
        }
    }
}
