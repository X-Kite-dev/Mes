package com.kitex.mom.qms.service.impl;

import static com.kitex.mom.qms.dto.inspection.QmsProcedureDispositionContract.*;
import static com.kitex.mom.qms.service.impl.QmsInspectionHistorySupport.require;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.databind.*;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.jackson.MomJavaTimeModule;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.qms.dto.*;
import com.kitex.mom.qms.dto.inspection.InspectionProcedureSourceContract;
import com.kitex.mom.qms.dto.inspection.QmsProcedureReturnContract;
import com.kitex.mom.qms.dto.resp.HandleFinishDTO;
import com.kitex.mom.qms.entity.*;
import com.kitex.mom.qms.mapper.*;
import com.kitex.mom.qms.service.QmsPlanEventOutboxService;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

import java.util.*;

/** 工序检验放行、让步及指定实物的正式返工处置，原件、任务、历史和待发事件同事务提交。 */
@Service
@RequiredArgsConstructor
public class QmsProcedureDispositionService {
    private static final ObjectMapper JSON =
            new ObjectMapper().registerModule(new MomJavaTimeModule());
    private static final String VERSION = "QMS_PROCEDURE_DISPOSITION_V1";
    private final QmsProcedureDispositionMapper mapper;
    private final QmsInspectionEventMapper events;
    private final QmsInspectionEventService journal;
    private final QmsPlanEventOutboxService plan;
    private final QmsInspectionHistorySupport access;

    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public boolean handleIfManaged(HandleFinishDTO command) {
        return handle(command, false);
    }

    /** 在原任务锁下复扫已过账实物，登记正式返工明细、历史、连续质检事件和计划待发。 */
    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public QmsReworkPieceDisposition.Detail confirmPiece(long task, long piece, String request, String canonical) {
        access.requireWrite();
        require(mapper.parentLocked(task, tenant(), factory()) != null, "当前工厂未找到原工序检验任务");
        var origin = readPiece(task, piece, request);
        require(origin != null && canonical != null && origin.canonical().equals(canonical.strip()), "请复扫已判退原件的规范码");
        if (origin.handleId() != null) {
            return origin;
        }
        var chain = journal.originals("PROCEDURE", task);
        require(!chain.isEmpty(), "缺少原检验判定，不能登记返工");
        var head = chain.get(chain.size() - 1);
        var command = new HandleFinishDTO();
        command.setId(task);
        command.setRequestId(PIECE_REWORK_PREFIX + request);
        command.setHandleResult("REWORK");
        command.setHandleNum(1);
        command.setHandleRemark(origin.reason());
        command.setExpectedEventId(head.getId());
        command.setExpectedFingerprint(head.getFingerprint());
        require(handle(command, true), "原检验任务未纳入正式事件管理");
        var saved = readPiece(task, piece, request);
        require(saved != null && saved.handleId() != null, "未读回原件的正式处置，整笔回滚");
        return saved;
    }

    /** 当班人员查询原申请。尚未过账返回空，已确认时同时显示当前实单和检验余量。 */
    @Transactional(readOnly = true)
    public QmsReworkPieceDisposition.Detail readPiece(long task, long piece, String request) {
        access.requireRead();
        require(task > 0 && piece > 0 && request != null
                && request.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"), "原任务、样本或申请号无效");
        require(mapper.pieceDispositionInstalled() && mapper.pieceDispositionReady(), "逐件正式处置尚未启用，请核对第 456 节");
        return mapper.postedPiece(tenant(), factory(), task, piece, request);
    }

    private boolean handle(HandleFinishDTO command, boolean piece) {
        access.requireScope();
        require(command != null && command.getId() != null && command.getId() > 0, "处置任务无效");
        String request = command.getRequestId() == null ? null : command.getRequestId().strip();
        var observed = mapper.parent(command.getId(), tenant(), factory());
        if (observed != null && !managed(observed)) {
            require(
                    command.getExpectedEventId() == null
                            && command.getExpectedFingerprint() == null,
                    "任务来源已变化，不能把正式处置降级到旧入口");
            return false;
        }
        require(piece || !"REWORK".equals(command.getHandleResult()), "正式工序检验返工请从已过账的实物办理");
        access.requireWrite();
        installed();
        var old = request == null ? null : mapper.receipt(tenant(), factory(), request);
        if (old != null) {
            replay(old, command);
            return true;
        }
        var task = mapper.parentLocked(command.getId(), tenant(), factory());
        require(managed(task), "处置任务来源已变化");
        old = mapper.receipt(tenant(), factory(), request);
        if (old != null) {
            replay(old, command);
            return true;
        }
        require(piece || !hasPieceRequest(task.getId()), "本任务有待交接的逐件返工申请，请从已检实物核对原单");
        require(
                piece || mapper.linkedCases(task.getId(), tenant(), factory()) == 0,
                "已关联NCR，须使用案件的MRB执行与验证流程，不能从工序处置直接放行");
        require(
                mapper.activeRevision(task.getId(), tenant(), factory()) == 0,
                "质检修订尚未完成现场同步，请先恢复原流程");
        require(mapper.activeDispositionPreparation(task.getId(), tenant(), factory()) == 0,
                "该任务有放行退回实物准备，请沿原申请办理或解除");
        var chain = journal.originals("PROCEDURE", task.getId());
        require(!chain.isEmpty(), "缺少原检验事件，不能从当前结论补造处置");
        var head = chain.get(chain.size() - 1);
        require(
                Objects.equals(command.getExpectedEventId(), head.getId())
                        && Objects.equals(command.getExpectedFingerprint(), head.getFingerprint()),
                "处置依据已变化，请重新读取可处置数量");
        JsonNode before = tree(head.getPayload()).get("source");
        require(
                before.equals(
                        source(events.procedureSnapshot(tenant(), factory(), task.getId(), false))),
                "当前任务与正式事件不一致，禁止补猜处置依据");
        Long receiptId = IdWorker.getId(),
                recordId = IdWorker.getId(),
                historyId = IdWorker.getId(),
                eventId = IdWorker.getId(),
                actor = actor();
        Date now = new Date();
        var user = SecurityUtils.getUser();
        String name = user.getName();
        if (name == null || name.isBlank()) name = user.getUsername();
        if (name == null || name.isBlank()) name = actor.toString();
        String raw =
                create(
                        new Identity(
                                receiptId,
                                tenant(),
                                factory(),
                                task.getId(),
                                recordId,
                                historyId,
                                actor,
                                name,
                                now,
                                SecurityUtils.getAuthentication().getName()),
                        command,
                        head.getId(),
                        head.getFingerprint(),
                        before);
        var proof = parse(raw);
        var after = proof.after();
        var record =
                new QmsInspectionProcedureHandleRecordEntity()
                        .setTaskId(task.getId())
                        .setRequestId(proof.requestId())
                        .setHandleNum(proof.quantity())
                        .setHandleResult(proof.kind())
                        .setHandleRemark(proof.reason())
                        .setHandlePersonId(actor)
                        .setHandlePersonName(name)
                        .setHandleTime(now)
                        .setStatus(!piece);
        record.setId(recordId);
        record.setTenantId(tenant());
        record.setFactoryCode(factory());
        record.setCreateBy(actor.toString());
        require(mapper.insertRecord(record) == 1, "处置明细未保存，已整体回滚");
        var history =
                new QmsInspectionProcedureHistoryEntity()
                        .setTaskId(task.getId())
                        .setType("DISPOSITION")
                        .setNum(proof.quantity())
                        .setTime(now)
                        .setDetailName(proof.kind() + "#" + recordId);
        history.setId(historyId);
        history.setTenantId(tenant());
        history.setFactoryCode(factory());
        // 历史账号与正式原件记录的认证账号一致，处置人主键另存于明细。
        history.setCreateBy(proof.body().path("recordedBy").textValue());
        require(mapper.insertHistory(history) == 1, "处置历史未保存，已整体回滚");
        require(
                mapper.insert(
                                new QmsProcedureDispositionReceiptEntity()
                                        .setId(receiptId)
                                        .setTenantId(tenant())
                                        .setFactoryCode(factory())
                                        .setTaskId(task.getId())
                                        .setRequestId(proof.requestId())
                                        .setHandleRecordId(recordId)
                                        .setHistoryId(historyId)
                                        .setEventId(eventId)
                                        .setPayload(raw)
                                        .setFingerprint(hash(raw))
                                        .setCreatedAt(now))
                        == 1,
                "处置原件未保存，已整体回滚");
        task.setUsableNum(after.path("usableNum").intValue())
                .setHandleNum(after.path("handleNum").intValue())
                .setHandleResult(after.path("handleResult").textValue())
                .setResult(after.path("result").textValue())
                .setStatus(after.path("status").textValue());
        require(
                mapper.updateTask(
                                task,
                                before.path("usableNum").intValue(),
                                before.path("handleNum").intValue(),
                                actor.toString())
                        == 1,
                "处置累计未保存，已整体回滚");
        var event = journal.captureDisposition(historyId, raw, eventId);
        require(event != null && Objects.equals(event.getId(), eventId), "处置未形成正式连续事件");
        var planned = plan.enqueueDisposition("PROCEDURE", task.getId(), recordId);
        require(planned != null && planned.getEventId() != null, "处置计划待发未保存，已整体回滚");
        return true;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public QmsProcedureDispositionBasisDTO basis(Long id) {
        return readBasis(id, false);
    }

    /** 同一检验批可为不同不合格样本分别申请；逐件入口另按实物和报工防重。 */
    QmsProcedureDispositionBasisDTO pieceBasis(Long id) {
        return readBasis(id, true);
    }

    private QmsProcedureDispositionBasisDTO readBasis(Long id, boolean piece) {
        access.requireRead();
        var task = mapper.parent(id, tenant(), factory());
        require(task != null, "当前组织不存在该检验任务");
        if (!managed(task)) return basis(task, "LEGACY", false, null, null);
        installed();
        var chain = journal.originals("PROCEDURE", id);
        var head = chain.isEmpty() ? null : chain.get(chain.size() - 1);
        try {
            verifiedSource(task, head);
        } catch (CheckedException | IllegalArgumentException invalid) {
            return basis(task, "EVENT", false, invalid.getMessage(), head);
        }
        return dispositionBasis(task, head, piece);
    }

    /**
     * 质检员从原报工核对任务级处置数量。普通 V2 的创建请求和指纹须与首个创建事件匹配，
     * 最新事件须与同组织任务的当前数量一致。缺少原件时不返回可操作数量。
     * @param id 原 QMS 工序检验任务主键
     * @param request MES 原报检及报工快照共同引用的创建请求号
     * @return 已复核的来源、检验阶段和本任务累计处置依据
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public QmsProcedureDispositionBasisDTO.FromReport reportBasis(Long id, String request) {
        access.requireRead();
        require(request != null && request.startsWith(InspectionProcedureSourceContract.REQUEST_PREFIX)
                && request.length() <= 200, "原报检创建请求无效");
        var task = mapper.parent(id, tenant(), factory());
        require(managed(task) && request.equals(task.getSourceRequestId()), "本厂质检任务与原报检不符");
        var head = verifiedReportHead(task);
        var source = tree(head.getPayload()).path("source");
        return new QmsProcedureDispositionBasisDTO.FromReport(request, source.path("labelType").textValue(),
                dispositionBasis(task, head, false));
    }

    /**
     * 仓库申请红冲时核对未办完整张检验单的正式放行。调用方已锁住原任务；
     * 审批或消费时须重新取同一原件，数量相同也不能跨过一次新的处置。
     * @param task 当前组织的工序检验任务
     * @return 已核实的最新放行或退回事件，供授权冻结事件号和指纹
     */
    QmsInspectionEventEntity partialReleaseHead(QmsInspectionProcedureTaskEntity task) {
        require(managed(task) && Objects.equals(task.getTenantId(), tenant())
                && Objects.equals(task.getFactoryCode(), factory()), "部分放行须有同厂 MES 原报检");
        var head = verifiedReportHead(task);
        require(("DISPOSITION".equals(head.getEventType()) || QmsProcedureReturnContract.ACTION.equals(head.getEventType()))
                && "UNHANDLED".equals(task.getStatus()) && "UN_QUALIFIED".equals(task.getResult())
                && task.getUsableNum() > 0 && task.getUsableNum() < task.getNum()
                && task.getUsableNum().equals(task.getHandleNum()), "当前任务缺少可用于成品红冲的正式部分放行");
        require(mapper.activeRevision(task.getId(), tenant(), factory()) == 0, "检验修订尚未完成，请先恢复原修订");
        return head;
    }

    /** 贯通原报检、建单事件和当前任务；最新事件的业务快照及检验阶段都须一致。 */
    private QmsInspectionEventEntity verifiedReportHead(QmsInspectionProcedureTaskEntity task) {
        installed();
        var chain = journal.originals("PROCEDURE", task.getId());
        require(!chain.isEmpty() && "CREATE".equals(chain.get(0).getEventType()), "原报检缺少正式创建事件");
        var created = tree(chain.get(0).getPayload()).path("source");
        require(task.getSourceRequestId().equals(created.path("sourceRequestId").asText())
                && Objects.equals(task.getSourceRequestFingerprint(), created.path("sourceRequestFingerprint").textValue()),
                "检验创建事件与原报检不一致");
        var head = chain.get(chain.size() - 1);
        var source = verifiedSource(task, head);
        require(created.path("labelType").equals(source.path("labelType")), "原检验阶段不一致");
        return head;
    }

    /** 比对正式事件和任务实时快照。有效的历史数量必须可按任务总量核平。 */
    JsonNode verifiedSource(QmsInspectionProcedureTaskEntity task, QmsInspectionEventEntity head) {
        require(head != null, "没有正式判定原件");
        var before = tree(head.getPayload()).path("source");
        require(before.equals(source(events.procedureSnapshot(tenant(), factory(), task.getId(), false))),
                "任务与正式原件不一致");
        validateSource(before);
        require(task.getNum() != null && task.getHandleNum() != null && task.getUsableNum() != null
                && task.getUsableNum() >= 0 && task.getHandleNum() >= task.getUsableNum()
                && task.getNum() >= task.getHandleNum(), "检验任务的总量、处置量和可用量未核平");
        return before;
    }

    /** 第 452 节启用后，查询本厂原检验任务尚待交接的逐件申请。 */
    private boolean hasPieceRequest(long task) {
        if (mapper.pieceDispositionInstalled()) {
            return mapper.unsettledPieces(tenant(), factory(), task);
        }
        return mapper.pieceRequestsInstalled() && mapper.pendingPieceRequest(tenant(), factory(), task);
    }

    /** 核对可处置余额及原件，批级办理还须排除正在逐件交接的任务。 */
    private QmsProcedureDispositionBasisDTO dispositionBasis(QmsInspectionProcedureTaskEntity task,
            QmsInspectionEventEntity head, boolean piece) {
        String reason = null;
        if (!"UN_QUALIFIED".equals(task.getResult()) || !"UNHANDLED".equals(task.getStatus())
                || task.getHandleNum() >= task.getNum() || (!task.getHandleNum().equals(task.getUsableNum())
                        && !(mapper.pieceDispositionInstalled() && task.getHandleResult() != null
                                && Arrays.asList(task.getHandleResult().split(",")).contains("REWORK")))) {
            reason = "当前没有可通过本入口接受的待处置量";
        } else if ((!piece || !mapper.pieceDispositionInstalled()) && mapper.linkedCases(task.getId(), tenant(), factory()) != 0) {
            reason = "已关联NCR，请使用案件的MRB执行与验证流程";
        } else if (mapper.activeRevision(task.getId(), tenant(), factory()) != 0) {
            reason = "修订尚在现场同步，请先恢复修订";
        } else if (mapper.activeDispositionPreparation(task.getId(), tenant(), factory()) != 0) {
            reason = "该任务有放行退回实物准备，请沿原申请办理或解除";
        } else if (!piece && hasPieceRequest(task.getId())) {
            reason = "本任务有待交接的逐件返工申请，请从已检实物核对原单";
        }
        return basis(task, "EVENT", reason == null, reason, head);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public QmsProcedureDispositionReceiptDTO lookup(Long task, String request) {
        return lookup(task, request, null, null);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public QmsProcedureDispositionReceiptDTO lookup(
            Long task, String request, Long expectedEventId, String expectedFingerprint) {
        access.requireRead();
        installed();
        require(
                task != null
                        && task > 0
                        && request != null
                        && request.matches("[A-Za-z0-9_-]{16,100}"),
                "处置查询标识无效");
        require(
                expectedEventId == null && expectedFingerprint == null
                        || expectedEventId != null
                                && expectedEventId > 0
                                && expectedFingerprint != null
                                && expectedFingerprint.matches("[0-9a-f]{64}"),
                "查询前件不完整");
        var row = mapper.receipt(tenant(), factory(), request);
        if (row == null) {
            require(mapper.parent(task, tenant(), factory()) != null, "当前组织不存在该检验任务");
            boolean stale = false;
            if (expectedEventId != null) {
                var chain = journal.originals("PROCEDURE", task);
                if (!chain.isEmpty()) {
                    var head = chain.get(chain.size() - 1);
                    stale =
                            !Objects.equals(head.getId(), expectedEventId)
                                    || !Objects.equals(head.getFingerprint(), expectedFingerprint);
                }
            }
            return new QmsProcedureDispositionReceiptDTO(
                    VERSION,
                    str(tenant()),
                    factory(),
                    str(actor()),
                    str(task),
                    request,
                    false,
                    stale,
                    str(expectedEventId),
                    expectedFingerprint,
                    null);
        }
        require(Objects.equals(row.getTaskId(), task), "处置请求不属于当前任务");
        Parsed p = audit(row);
        JsonNode j = p.body();
        var receipt =
                new QmsProcedureDispositionReceiptDTO.Receipt(
                        str(task),
                        p.requestId(),
                        p.quantity(),
                        p.kind(),
                        p.reason(),
                        p.authorizationRef(),
                        p.concessionUnrestricted(),
                        j.path("previousEventId").textValue(),
                        j.path("previousFingerprint").textValue(),
                        str(row.getId()),
                        str(row.getEventId()),
                        str(p.actorId()),
                        p.after().path("handleNum").intValue(),
                        p.after().path("usableNum").intValue(),
                        p.after().path("result").textValue(),
                        mapper.delivery(row.getEventId(), tenant(), factory()));
        return new QmsProcedureDispositionReceiptDTO(
                VERSION,
                str(tenant()),
                factory(),
                str(actor()),
                str(task),
                request,
                true,
                false,
                str(expectedEventId),
                expectedFingerprint,
                receipt);
    }

    private void replay(QmsProcedureDispositionReceiptEntity row, HandleFinishDTO command) {
        var p = audit(row);
        require(matches(p, command, actor()), "同一处置请求已用于不同任务、人员、数量、原因或授权，不能换件重送");
    }

    /** 核对单次处置的原请求、明细、历史、事件及发件，供放行退回复用。 */
    Parsed audit(QmsProcedureDispositionReceiptEntity row) {
        require(
                Objects.equals(row.getTenantId(), tenant())
                        && Objects.equals(row.getFactoryCode(), factory())
                        && row.getPayload() != null
                        && hash(row.getPayload()).equals(row.getFingerprint())
                        && row.getCreatedAt() != null,
                "处置原件组织或SHA损坏");
        Parsed p = parse(row.getPayload());
        JsonNode j = p.body();
        require(
                str(row.getId()).equals(j.path("receiptId").textValue())
                        && str(row.getTaskId()).equals(j.path("taskId").textValue())
                        && row.getRequestId().equals(p.requestId())
                        && str(row.getHandleRecordId()).equals(j.path("handleRecordId").textValue())
                        && str(row.getHistoryId()).equals(j.path("historyId").textValue())
                        && row.getCreatedAt()
                                .toInstant()
                                .toString()
                                .equals(j.path("handledAt").textValue()),
                "处置原件索引不一致");
        var record = mapper.handleRecord(row.getHandleRecordId(), tenant(), factory());
        var h = mapper.history(row.getHistoryId(), tenant(), factory());
        require(
                record != null
                        && Objects.equals(record.getTaskId(), row.getTaskId())
                        && Objects.equals(record.getRequestId(), p.requestId())
                        && Objects.equals(record.getHandleNum(), p.quantity())
                        && Objects.equals(record.getHandleResult(), p.kind())
                        && Objects.equals(record.getHandleRemark(), p.reason())
                        && Objects.equals(record.getHandlePersonId(), p.actorId())
                        && Objects.equals(
                                record.getHandlePersonName(), j.path("handledByName").textValue())
                        && Objects.equals(record.getHandleTime(), row.getCreatedAt())
                        && h != null
                        && Objects.equals(h.getTaskId(), row.getTaskId())
                        && "DISPOSITION".equals(h.getType())
                        && Objects.equals(h.getNum(), p.quantity())
                        && Objects.equals(h.getTime(), row.getCreatedAt())
                        && h.getQualifiedStatus() == null
                        && Objects.equals(h.getCreateBy(), j.path("recordedBy").textValue()),
                "处置明细或历史与正式原件不一致");
        var event = mapper.event(row.getEventId(), tenant(), factory());
        JsonNode root = QmsInspectionEventDeliveryCodec.raw(event);
        require(
                root.path("dispositionPayload").textValue().equals(row.getPayload())
                        && root.path("dispositionFingerprint")
                                .textValue()
                                .equals(row.getFingerprint())
                        && mapper.delivery(row.getEventId(), tenant(), factory()) != null,
                "处置缺少同件正式事件或可靠发件");
        return p;
    }

    private QmsProcedureDispositionBasisDTO basis(
            QmsInspectionProcedureTaskEntity t,
            String mode,
            boolean eligible,
            String reason,
            QmsInspectionEventEntity event) {
        Integer remaining =
                t.getNum() != null && t.getHandleNum() != null
                        ? t.getNum() - t.getHandleNum()
                        : null;
        return new QmsProcedureDispositionBasisDTO(
                VERSION,
                str(tenant()),
                factory(),
                str(actor()),
                str(t.getId()),
                mode,
                eligible,
                reason,
                t.getNum(),
                t.getHandleNum(),
                t.getUsableNum(),
                remaining,
                event == null ? null : str(event.getId()),
                event == null ? null : event.getFingerprint(),
                t.getResult());
    }

    private JsonNode source(Map<String, Object> map) {
        require(map != null, "缺少实际任务来源");
        JsonNode all = JSON.valueToTree(map);
        Map<String, Object> out = new TreeMap<>();
        for (String k : SOURCE_FIELDS) {
            JsonNode n = all.get(k);
            out.put(k, n == null || n.isNull() ? null : "standardId".equals(k) ? n.asText() : n);
        }
        return JSON.valueToTree(out);
    }

    private boolean managed(QmsInspectionProcedureTaskEntity t) {
        return t != null
                && t.getSourceRequestId() != null
                && t.getSourceRequestId()
                        .startsWith(InspectionProcedureSourceContract.REQUEST_PREFIX);
    }

    private void installed() {
        require(Integer.valueOf(1).equals(mapper.ready()), "请先安装并核验工序处置结构366");
    }

    private static JsonNode tree(String raw) {
        try {
            return JSON.readTree(raw);
        } catch (Exception e) {
            throw new IllegalArgumentException("处置来源原文不可解析", e);
        }
    }

    private static Long tenant() {
        return TenantContextHolder.getTenantId();
    }

    private static String factory() {
        return FactoryContextHolder.getFactoryCode();
    }

    private static Long actor() {
        var u = SecurityUtils.getUser();
        require(u != null && u.getId() != null && u.getId() > 0, "处置须实名登录");
        return u.getId();
    }

    private static String str(Long n) {
        return n == null ? null : n.toString();
    }
}
