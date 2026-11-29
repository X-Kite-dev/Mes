package com.kitex.mom.wms.service.impl;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantBroker;
import com.kitex.mom.qms.api.feign.RemoteQmsFinishedGoodsDecisionReversalService;
import com.kitex.mom.qms.dto.QmsFinishedGoodsDecisionReversalExecutionEvent;
import com.kitex.mom.wms.entity.WmsFinishedGoodsReceiptCorrectionEntity;
import com.kitex.mom.wms.entity.WmsQmsFinishedGoodsDecisionReversalOutboxEntity;
import com.kitex.mom.wms.mapper.WmsFinishedGoodsReceiptCorrectionMapper;
import com.kitex.mom.wms.mapper.WmsQmsFinishedGoodsDecisionReversalOutboxMapper;
import com.kitex.mom.wms.service.WmsQmsFinishedGoodsDecisionReversalOutboxService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * WMS实物红冲结果向QMS的租约式可靠投递实现。
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class WmsQmsFinishedGoodsDecisionReversalOutboxServiceImpl
        extends ServiceImpl<WmsQmsFinishedGoodsDecisionReversalOutboxMapper,
        WmsQmsFinishedGoodsDecisionReversalOutboxEntity>
        implements WmsQmsFinishedGoodsDecisionReversalOutboxService {

    private final WmsFinishedGoodsReceiptCorrectionMapper correctionMapper;
    private final RemoteQmsFinishedGoodsDecisionReversalService qmsService;
    private final PlatformTransactionManager transactionManager;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(WmsFinishedGoodsReceiptCorrectionEntity correction,
                        QmsFinishedGoodsDecisionReversalExecutionEvent event) {
        require(correction != null && correction.getId() != null && correction.getQmsDecisionReversalId() != null
                        && event != null && Objects.equals(event.getFingerprint(), event.calculateFingerprint()),
                "成品质量逆向执行待投递事实不完整");
        WmsQmsFinishedGoodsDecisionReversalOutboxEntity existing = getOne(
                new LambdaQueryWrapper<WmsQmsFinishedGoodsDecisionReversalOutboxEntity>()
                        .eq(WmsQmsFinishedGoodsDecisionReversalOutboxEntity::getEventId, event.getEventId()), false);
        if (existing != null) {
            if (!Objects.equals(existing.getFingerprint(), event.getFingerprint())) {
                // 旧原单可能被 PostgreSQL 进位一微秒。续投仍须用全部原字段复得已有事件指纹。
                QmsFinishedGoodsDecisionReversalExecutionEvent frozen = readFrozenEvent(existing);
                require(JSONUtil.parseObj(existing.getPayloadJson()).get("executedTime") instanceof Number
                                && Objects.equals(event.getExecutedTime(), frozen.getExecutedTime().plusNanos(1000)),
                        "同一成品质量逆向执行事件已有不同执行时间");
                frozen.setExecutedTime(event.getExecutedTime());
                require(Objects.equals(event.getFingerprint(), frozen.calculateFingerprint()),
                        "同一成品质量逆向执行事件已有不同冻结事实");
            }
            return;
        }
        WmsQmsFinishedGoodsDecisionReversalOutboxEntity row =
                new WmsQmsFinishedGoodsDecisionReversalOutboxEntity()
                        .setEventId(event.getEventId()).setCorrectionId(correction.getId())
                        .setReversalId(correction.getQmsDecisionReversalId())
                        .setFingerprint(event.getFingerprint())
                        .setPayloadJson(JSONUtil.parseObj(event)
                                .set("executedTime", event.getExecutedTime().toString()).toString())
                        .setStatus("PENDING").setAttemptCount(0).setCycleAttempts(0)
                        .setNextAttemptTime(LocalDateTime.now()).setFactoryCode(correction.getFactoryCode());
        require(save(row), "成品质量逆向执行待投递事实保存失败，WMS事务回滚");
        correction.setQmsExecutionReceiptStatus("PENDING");
        require(correctionMapper.updateById(correction) == 1, "红冲申请QMS执行回执状态保存失败");
    }

    @Override
    public int processDue(int limit) {
        int delivered = 0;
        int batchSize = Math.min(100, Math.max(1, limit));
        var candidates = baseMapper.dueAcrossTenants(LocalDateTime.now(), batchSize);
        for (WmsQmsFinishedGoodsDecisionReversalOutboxEntity candidate : candidates) {
            String previous = FactoryContextHolder.getFactoryCode();
            try {
                FactoryContextHolder.setFactoryCode(candidate.getFactoryCode());
                WmsQmsFinishedGoodsDecisionReversalOutboxEntity result = candidate.getTenantId() == null
                        ? dispatch(candidate)
                        : TenantBroker.applyAs(candidate.getTenantId(), ignored -> dispatch(candidate));
                if (result != null && "DELIVERED".equals(result.getStatus())) {
                    delivered++;
                }
            } catch (RuntimeException exception) {
                log.warn("WMS成品质量逆向执行结果调度失败，outboxId={}，原因={}",
                        candidate.getId(), safeError(exception));
            } finally {
                FactoryContextHolder.setFactoryCode(previous);
            }
        }
        return delivered;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public int resetCorrection(Long correctionId) {
        require(correctionMapper.lockExecutedForDelivery(correctionId, FactoryContextHolder.getFactoryCode()) != null,
                "当前工厂缺少可续投的已执行红冲申请");
        List<WmsQmsFinishedGoodsDecisionReversalOutboxEntity> rows = list(
                new LambdaQueryWrapper<WmsQmsFinishedGoodsDecisionReversalOutboxEntity>()
                        .eq(WmsQmsFinishedGoodsDecisionReversalOutboxEntity::getCorrectionId, correctionId)
                        .ne(WmsQmsFinishedGoodsDecisionReversalOutboxEntity::getStatus, "DELIVERED")
                        .orderByAsc(WmsQmsFinishedGoodsDecisionReversalOutboxEntity::getId));
        LocalDateTime now = LocalDateTime.now();
        for (WmsQmsFinishedGoodsDecisionReversalOutboxEntity row : rows) {
            require(!"SENDING".equals(row.getStatus()) || row.getLeaseUntil() == null
                    || !row.getLeaseUntil().isAfter(now), "QMS执行结果正在投递，请等待当前租约结束");
            row.setStatus("PENDING").setCycleAttempts(0).setNextAttemptTime(now)
                    .setLeaseToken(null).setLeaseUntil(null).setLastError(null);
            require(updateById(row), "QMS执行结果重试状态保存失败");
        }
        if (!rows.isEmpty()) updateCorrectionReceipt(correctionId, "PENDING", null);
        return rows.size();
    }

    private WmsQmsFinishedGoodsDecisionReversalOutboxEntity dispatch(WmsQmsFinishedGoodsDecisionReversalOutboxEntity candidate) {
        require(!TransactionSynchronizationManager.isActualTransactionActive(),
                "禁止在WMS红冲源事务内远程投递QMS执行结果");
        WmsQmsFinishedGoodsDecisionReversalOutboxEntity claimed = tx().execute(status -> {
            WmsQmsFinishedGoodsDecisionReversalOutboxEntity row = lock(candidate);
            LocalDateTime now = LocalDateTime.now();
            if ("DELIVERED".equals(row.getStatus()) || "DEAD".equals(row.getStatus())) return null;
            if ("SENDING".equals(row.getStatus()) && row.getLeaseUntil() != null
                    && row.getLeaseUntil().isAfter(now)) return null;
            if (!"SENDING".equals(row.getStatus()) && row.getNextAttemptTime() != null
                    && row.getNextAttemptTime().isAfter(now)) return null;
            row.setStatus("SENDING").setLeaseToken(UUID.randomUUID().toString())
                    .setLeaseUntil(now.plusMinutes(2)).setNextAttemptTime(null)
                    .setAttemptCount(row.getAttemptCount() + 1).setCycleAttempts(row.getCycleAttempts() + 1);
            require(updateById(row), "QMS执行结果投递租约保存失败");
            updateCorrectionReceipt(row.getCorrectionId(), "SENDING", null);
            return row;
        });
        if (claimed == null) {
            return null;
        }
        try {
            QmsFinishedGoodsDecisionReversalExecutionEvent event = readFrozenEvent(claimed);
            R<QmsFinishedGoodsDecisionReversalExecutionEvent.Receipt> lookup =
                    qmsService.executionReceipt(claimed.getEventId());
            require(lookup != null && lookup.isOk(), "QMS质量逆向执行回执查询失败");
            QmsFinishedGoodsDecisionReversalExecutionEvent.Receipt receipt = lookup.getData();
            if (receipt == null) {
                R<QmsFinishedGoodsDecisionReversalExecutionEvent.Receipt> response =
                        qmsService.receiveExecution(event);
                require(response != null && response.isOk(), "QMS未确认质量逆向执行结果");
                receipt = response.getData();
            }
            require(receipt != null && receipt.matches(event) && receipt.getAcceptedTime() != null,
                    "QMS质量逆向执行永久回执与冻结事件不一致");
            QmsFinishedGoodsDecisionReversalExecutionEvent.Receipt accepted = receipt;
            return tx().execute(status -> {
                WmsQmsFinishedGoodsDecisionReversalOutboxEntity row = lock(candidate);
                if (!Objects.equals(row.getLeaseToken(), claimed.getLeaseToken())) {
                    return null;
                }
                String receiptJson = JSONUtil.toJsonStr(accepted);
                row.setStatus("DELIVERED").setReceiptJson(receiptJson).setDeliveredTime(LocalDateTime.now())
                        .setLeaseToken(null).setLeaseUntil(null).setNextAttemptTime(null).setLastError(null);
                require(updateById(row), "QMS质量逆向执行永久回执保存失败");
                updateCorrectionReceipt(row.getCorrectionId(), "DELIVERED", receiptJson);
                return row;
            });
        } catch (Exception exception) {
            return tx().execute(status -> {
                WmsQmsFinishedGoodsDecisionReversalOutboxEntity row = lock(candidate);
                if (!Objects.equals(row.getLeaseToken(), claimed.getLeaseToken())) {
                    return null;
                }
                boolean dead = row.getCycleAttempts() >= 5;
                row.setStatus(dead ? "DEAD" : "RETRY").setLastError(safeError(exception))
                        .setLeaseToken(null).setLeaseUntil(null)
                        .setNextAttemptTime(dead ? null : LocalDateTime.now().plusSeconds(
                                Math.min(1800, 30L << Math.min(row.getCycleAttempts(), 6))));
                require(updateById(row), "QMS执行结果失败状态保存失败");
                updateCorrectionReceipt(row.getCorrectionId(), dead ? "DEAD" : "PENDING", null);
                return row;
            });
        }
    }

    /**
     * 核验原始投递事件。新版用本地时间文本保存微秒；旧版毫秒值仅在能从同组织的已执行原单
     * 还原时间、并重现整份原指纹时使用。整个过程只读，不更换事件号或覆盖冻结载荷。
     */
    private QmsFinishedGoodsDecisionReversalExecutionEvent readFrozenEvent(
            WmsQmsFinishedGoodsDecisionReversalOutboxEntity row) {
        JSONObject payload = JSONUtil.parseObj(row.getPayloadJson());
        Object rawTime = payload.get("executedTime");
        if (rawTime instanceof String) {
            payload.remove("executedTime");
        }
        QmsFinishedGoodsDecisionReversalExecutionEvent event =
                payload.toBean(QmsFinishedGoodsDecisionReversalExecutionEvent.class);
        if (rawTime instanceof String text) {
            event.setExecutedTime(LocalDateTime.parse(text));
        }
        require(Objects.equals(event.getEventId(), row.getEventId())
                        && Objects.equals(event.getReversalId(), row.getReversalId())
                        && Objects.equals(event.getWmsCorrectionId(), row.getCorrectionId())
                        && Objects.equals(event.getFactoryCode(), row.getFactoryCode())
                        && Objects.equals(event.getFingerprint(), row.getFingerprint()) && event.getExecutedTime() != null,
                "冻结的QMS质量逆向执行来源不一致");
        if (Objects.equals(row.getFingerprint(), event.calculateFingerprint())) {
            return event;
        }
        if (rawTime instanceof Number) {
            WmsFinishedGoodsReceiptCorrectionEntity original = correctionMapper.selectById(row.getCorrectionId());
            require(original != null && "EXECUTED".equals(original.getStatus())
                            && Objects.equals(original.getFactoryCode(), row.getFactoryCode())
                            && Objects.equals(original.getTenantId(), row.getTenantId())
                            && Objects.equals(original.getQmsDecisionReversalId(), row.getReversalId())
                            && original.getExecutedTime() != null,
                    "旧质量回执无法查回同组织的已执行原单");
            LocalDateTime stored = original.getExecutedTime();
            LocalDateTime millis = event.getExecutedTime();
            // PostgreSQL 可对原纳秒时间四舍五入，旧发布端计算指纹时则向下截到微秒。
            for (LocalDateTime candidate : List.of(stored, stored.minusNanos(1000))) {
                if (candidate.truncatedTo(ChronoUnit.MILLIS).equals(millis)) {
                    event.setExecutedTime(candidate);
                    if (Objects.equals(row.getFingerprint(), event.calculateFingerprint())) {
                        return event;
                    }
                }
            }
        }
        throw new CheckedException("冻结的QMS质量逆向执行载荷与原指纹不符");
    }

    private void updateCorrectionReceipt(Long correctionId, String status, String receiptJson) {
        // QMS 回执与 MES 入库红冲结果独立到达，局部更新保留原单上已经确认的 MES 字段。
        var update = new LambdaUpdateWrapper<WmsFinishedGoodsReceiptCorrectionEntity>()
                .eq(WmsFinishedGoodsReceiptCorrectionEntity::getId, correctionId)
                .eq(WmsFinishedGoodsReceiptCorrectionEntity::getFactoryCode, FactoryContextHolder.getFactoryCode())
                .eq(WmsFinishedGoodsReceiptCorrectionEntity::getStatus, "EXECUTED")
                .set(WmsFinishedGoodsReceiptCorrectionEntity::getQmsExecutionReceiptStatus, status)
                .set(receiptJson != null, WmsFinishedGoodsReceiptCorrectionEntity::getQmsExecutionReceiptJson, receiptJson);
        require(correctionMapper.update(null, update) == 1, "红冲申请QMS执行回执状态更新失败");
    }

    /** 每段本地事务均按人工续投的顺序加锁，远程请求期间释放主账和事件锁。 */
    private WmsQmsFinishedGoodsDecisionReversalOutboxEntity lock(WmsQmsFinishedGoodsDecisionReversalOutboxEntity candidate) {
        require(correctionMapper.lockExecutedForDelivery(candidate.getCorrectionId(), candidate.getFactoryCode()) != null,
                "当前工厂缺少事件所属的已执行红冲申请");
        WmsQmsFinishedGoodsDecisionReversalOutboxEntity row = getOne(
                new LambdaQueryWrapper<WmsQmsFinishedGoodsDecisionReversalOutboxEntity>()
                        .eq(WmsQmsFinishedGoodsDecisionReversalOutboxEntity::getId, candidate.getId())
                        .eq(WmsQmsFinishedGoodsDecisionReversalOutboxEntity::getCorrectionId, candidate.getCorrectionId())
                        .eq(WmsQmsFinishedGoodsDecisionReversalOutboxEntity::getFactoryCode, candidate.getFactoryCode())
                        .last("FOR UPDATE"), false);
        require(row != null, "成品质量逆向执行投递事件不存在");
        return row;
    }

    private TransactionTemplate tx() {
        return new TransactionTemplate(transactionManager);
    }

    private String safeError(Exception exception) {
        String message = StrUtil.blankToDefault(exception.getMessage(), exception.getClass().getSimpleName());
        return message.substring(0, Math.min(1000, message.length()));
    }

    private void require(boolean value, String message) {
        if (!value) throw new CheckedException(message);
    }
}
