package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.dto.MesFinishedGoodsReceiptReverseEvent;
import com.kitex.mom.mes.entity.*;
import com.kitex.mom.mes.mapper.*;
import com.kitex.mom.mes.service.MesFinishedGoodsReceiptReverseInboxService;
import com.kitex.mom.mes.service.MesInboundAllocationService;
import com.kitex.mom.plan.feign.RemotePlnIssueService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;

/**
 * 以WMS永久事件为边界反向恢复MES成品入库数量、报工来源可用量、APS来源分摊和PLAN完成量。
 *
 * <p>PLAN接口自身以requestId永久防重；若远端已成功而本地事务回滚，WMS重投同一事件时
 * 会用相同回调号继续完成，不会重复冲减。</p>
 */
@Service
@RequiredArgsConstructor
public class MesFinishedGoodsReceiptReverseInboxServiceImpl
        extends ServiceImpl<MesFinishedGoodsReceiptReverseInboxMapper, MesFinishedGoodsReceiptReverseInboxEntity>
        implements MesFinishedGoodsReceiptReverseInboxService {

    private final MesTaskInWmsReceiptMapper receiptMapper;
    private final MesTaskInWmsReceiptDetailMapper receiptDetailMapper;
    private final MesTaskInWmsReceiptReverseDetailMapper reverseDetailMapper;
    private final MesTaskMapper taskMapper;
    private final MesTaskCommandGuard taskCommands;
    private final MesInboundPlanRelease planRelease;
    private final MesInboundAllocationService allocationLedger;
    private final RemotePlnIssueService planService;

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public MesFinishedGoodsReceiptReverseEvent.Receipt receive(MesFinishedGoodsReceiptReverseEvent event) {
        require(event != null && Objects.equals(event.getFingerprint(), event.calculateFingerprint()),
                "WMS成品实物红冲事件指纹不一致");
        require(Objects.equals(event.getFactoryCode(), currentFactory()), "红冲事件与当前调用工厂不一致");
        // 两个投递者可能同时没查到回执。取得与正向入库共同的原号锁后再读，后到者返回已提交的原件。
        receiptMapper.lockRequest(event.getSourceMesInboundRequestId());
        var existing = receipt(event.getEventId());
        if (existing != null) {
            require(existing.matches(event),
                    "同一成品实物红冲事件不能覆盖不同事实");
            return existing;
        }

        MesTaskInWmsReceiptEntity source = receiptMapper.selectOne(
                new LambdaQueryWrapper<MesTaskInWmsReceiptEntity>()
                        .eq(MesTaskInWmsReceiptEntity::getTenantId, TenantContextHolder.getTenantId())
                        .eq(MesTaskInWmsReceiptEntity::getRequestId, event.getSourceMesInboundRequestId())
                        .eq(MesTaskInWmsReceiptEntity::getFactoryCode, event.getFactoryCode())
                        .last("FOR UPDATE"), false);
        require(source != null, "WMS红冲没有对应的MES成品入库永久回执");
        require(Objects.equals(source.getRequestFingerprint(), event.getSourceRequestFingerprint()),
                "WMS通知冻结的MES入库命令指纹与原回执不一致");
        require(source.getVoidNoticeId() == null, "未收货已作废的通知不能办理实物红冲");
        BigDecimal receiptQuantity = zero(source.getInStockQuantity());
        BigDecimal alreadyReversed = zero(source.getReversedQuantity());
        // 原通知的前件未到或尚待 PLAN 确认时，后件留在 WMS 原投递箱续投。
        if (event.getVersion() >= 3) {
            require(alreadyReversed.compareTo(event.getPreviousReversedQuantity()) == 0,
                    "原通知前序红冲尚未核平，请先恢复上一笔 MES 回执");
        }
        BigDecimal remainingReceipt = receiptQuantity.subtract(alreadyReversed);
        require(receiptQuantity.signum() > 0 && alreadyReversed.signum() >= 0
                        && remainingReceipt.signum() >= 0,
                "MES成品入库回执累计红冲数量异常");
        require(event.getReverseQuantity().compareTo(remainingReceipt) <= 0,
                "本次红冲数量超过MES原入库回执剩余可红冲数量");

        MesTaskEntity task = taskMapper.selectOne(new LambdaQueryWrapper<MesTaskEntity>()
                .eq(MesTaskEntity::getId, source.getMesTaskId())
                .eq(MesTaskEntity::getFactoryCode, event.getFactoryCode()).last("FOR UPDATE"), false);
        require(task != null && Objects.equals(task.getCode(), source.getMesTaskCode()),
                "MES成品入库回执对应生产工单不存在或归属漂移");
        taskCommands.requireApsInboundMutationOpen(task, null);
        MesBatchInboundAllocation.mode(task).checkQuantity(event.getReverseQuantity());
        var reverseAllocations = releases(source, event.getReverseQuantity(), event.getStockLines(), true);

        BigDecimal inStock = zero(task.getInStockNum());
        require(inStock.compareTo(event.getReverseQuantity()) >= 0, "生产工单当前已入库量不足以红冲");
        reversePlan(task, source, event);
        task.setInStockNum(inStock.subtract(event.getReverseQuantity()));
        task.setUnInStockNum(zero(task.getUnInStockNum()).add(event.getReverseQuantity()));
        require(taskMapper.updateById(task) == 1, "MES生产工单成品入库数量回冲失败");

        // 永久回执的 JSON 保存到毫秒，首次确认与重复投递返回同一受理时刻。
        LocalDateTime accepted = LocalDateTime.now().truncatedTo(ChronoUnit.MILLIS);
        MesFinishedGoodsReceiptReverseEvent.Receipt response = new MesFinishedGoodsReceiptReverseEvent.Receipt()
                .setEventId(event.getEventId()).setFingerprint(event.getFingerprint())
                .setCorrectionId(event.getCorrectionId()).setWmsNoticeId(event.getWmsNoticeId())
                .setSourceMesInboundRequestId(event.getSourceMesInboundRequestId())
                .setMesReceiptId(source.getId()).setMesTaskId(task.getId()).setMesTaskCode(task.getCode())
                .setReversedQuantity(event.getReverseQuantity()).setFactoryCode(event.getFactoryCode())
                .setAcceptedTime(accepted);
        MesFinishedGoodsReceiptReverseInboxEntity inbox = new MesFinishedGoodsReceiptReverseInboxEntity()
                .setEventId(event.getEventId()).setFingerprint(event.getFingerprint())
                .setCorrectionId(event.getCorrectionId()).setWmsNoticeId(event.getWmsNoticeId())
                .setSourceMesInboundRequestId(event.getSourceMesInboundRequestId())
                .setMesReceiptId(source.getId()).setMesTaskId(task.getId())
                .setReversedQuantity(event.getReverseQuantity()).setPayloadJson(JSONUtil.toJsonStr(event))
                .setReceiptJson(JSONUtil.toJsonStr(response)).setAcceptedTime(accepted)
                .setFactoryCode(event.getFactoryCode());
        require(save(inbox), "MES成品实物红冲永久回执保存失败");
        for (var allocation : reverseAllocations) {
            MesTaskInWmsReceiptDetailEntity detail = allocation.detail();
            require(reverseDetailMapper.insert(new MesTaskInWmsReceiptReverseDetailEntity()
                    .setInboxId(inbox.getId()).setReceiptId(source.getId()).setReceiptDetailId(detail.getId())
                    .setReportId(detail.getReportId()).setReversedQuantity(allocation.quantity())
                    .setFactoryCode(event.getFactoryCode())) == 1, "MES成品入库报工来源反向明细保存失败");
        }
        BigDecimal cumulativeReversed = alreadyReversed.add(event.getReverseQuantity());
        source.setReversalStatus(cumulativeReversed.compareTo(receiptQuantity) == 0
                        ? "REVERSED" : "PARTIALLY_REVERSED")
                .setReverseEventId(event.getEventId())
                .setReversedQuantity(cumulativeReversed).setReversedTime(accepted);
        require(receiptMapper.updateById(source) == 1, "MES原成品入库回执红冲状态保存失败");
        return response;
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public void checkSources(MesFinishedGoodsReceiptReverseEvent.SourceCheck check) {
        require(check != null && Objects.equals(currentFactory(), check.getFactoryCode())
                        && StrUtil.isNotBlank(check.getRequestId()) && StrUtil.isNotBlank(check.getFingerprint()),
                "请按当前工厂和 MES 原入库申请核对红冲");
        MesFinishedGoodsReceiptReverseEvent.validateStockLines(check.getStockLines(), check.getQuantity());
        var receipt = receiptMapper.selectOne(new LambdaQueryWrapper<MesTaskInWmsReceiptEntity>()
                .eq(MesTaskInWmsReceiptEntity::getTenantId, TenantContextHolder.getTenantId())
                .eq(MesTaskInWmsReceiptEntity::getFactoryCode, check.getFactoryCode())
                .eq(MesTaskInWmsReceiptEntity::getRequestId, check.getRequestId()));
        require(receipt != null && receipt.getVoidNoticeId() == null
                        && Objects.equals(receipt.getRequestFingerprint(), check.getFingerprint()),
                "红冲未能核对原工厂的有效 MES 成品入库回执");
        require(check.getPreviousQuantity() != null
                        && zero(receipt.getReversedQuantity()).compareTo(check.getPreviousQuantity()) == 0,
                "原通知前序红冲尚未核平，请先恢复上一笔 MES 回执");
        var task = taskMapper.selectOne(new LambdaQueryWrapper<MesTaskEntity>()
                .eq(MesTaskEntity::getId, receipt.getMesTaskId())
                .eq(MesTaskEntity::getTenantId, receipt.getTenantId())
                .eq(MesTaskEntity::getFactoryCode, receipt.getFactoryCode())
                .eq(MesTaskEntity::getCode, receipt.getMesTaskCode()));
        require(task != null, "红冲未能核对原工单的入库分摊方式");
        taskCommands.requireApsInboundMutationOpen(task, null);
        MesBatchInboundAllocation.mode(task).checkQuantity(check.getQuantity());
        releases(receipt, check.getQuantity(), check.getStockLines(), false);
        require(zero(task.getInStockNum()).compareTo(check.getQuantity()) >= 0, "生产工单当前已入库量不足以红冲");
        planRelease.requireApsSharesAvailable(task, receipt, check.getQuantity());
    }

    /** 提交前只读检查与收件事务使用相同分配规则；正式收件在原工单锁内重查净余额。 */
    private List<MesReceiptReverseAllocation.Release> releases(MesTaskInWmsReceiptEntity receipt,
            BigDecimal quantity, List<MesFinishedGoodsReceiptReverseEvent.StockLine> lines, boolean lock) {
        var active = allocationLedger.activeByTask(receipt.getMesTaskCode(), receipt.getFactoryCode(), lock).stream()
                .filter(item -> Objects.equals(item.getReceiptId(), receipt.getId()))
                .toList();
        BigDecimal occupied = active.stream().map(MesTaskInWmsReceiptDetailEntity::getAllocatedQuantity)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal remaining = zero(receipt.getInStockQuantity()).subtract(zero(receipt.getReversedQuantity()));
        require(!active.isEmpty() && occupied.compareTo(remaining) == 0 && occupied.compareTo(quantity) >= 0,
                "原 MES 成品入库剩余报工来源与回执净额不守恒或可红冲数量不足");
        // 整笔剩余量全部退清且仓库没有条码时，各报工必须释放全部余额，历史缺码也能唯一核算。
        if (lines == null || (occupied.compareTo(quantity) == 0
                && lines.stream().allMatch(line -> line.getBarcode() == null))) {
            return MesReceiptReverseAllocation.byQuantity(active, quantity);
        }
        var origins = receiptDetailMapper.reverseOrigins(TenantContextHolder.getTenantId(), receipt.getFactoryCode(),
                receipt.getId(), receipt.getMesTaskCode());
        return MesReceiptReverseAllocation.byStock(origins, active, lines, quantity);
    }

    /** 普通单按原计划回冲，APS 批次仅从本次入库回执的冻结份额回冲，回调按事件与计划永久防重。 */
    private void reversePlan(MesTaskEntity task, MesTaskInWmsReceiptEntity receipt,
            MesFinishedGoodsReceiptReverseEvent event) {
        var source = new MesInboundPlanRelease.Origin("MES:IN_WMS_REVERSE:", event.getEventId(),
                event.getSourceMesInboundRequestId(), "WMS成品实物红冲已批准", event.getReason());
        var callbacks = planRelease.allocate(task, receipt, event.getReverseQuantity(), source);
        R<Boolean> result = callbacks.isEmpty() ? R.ok(Boolean.TRUE) : planService.edit(callbacks);
        require(result != null && result.isOk() && Boolean.TRUE.equals(result.getData()),
                "PLAN未确认成品入库负向回写");
    }

    @Override
    @Transactional(readOnly = true)
    public MesFinishedGoodsReceiptReverseEvent.Receipt receipt(String eventId) {
        require(StrUtil.isNotBlank(eventId) && eventId.length() <= 100, "成品实物红冲事件号为空或过长");
        MesFinishedGoodsReceiptReverseInboxEntity row = getOne(
                new LambdaQueryWrapper<MesFinishedGoodsReceiptReverseInboxEntity>()
                        .eq(MesFinishedGoodsReceiptReverseInboxEntity::getTenantId, TenantContextHolder.getTenantId())
                        .eq(MesFinishedGoodsReceiptReverseInboxEntity::getFactoryCode, currentFactory())
                        .eq(MesFinishedGoodsReceiptReverseInboxEntity::getEventId, eventId), false);
        if (row == null) {
            return null;
        }
        MesFinishedGoodsReceiptReverseEvent.Receipt result = JSONUtil.toBean(
                row.getReceiptJson(), MesFinishedGoodsReceiptReverseEvent.Receipt.class);
        require(result != null && Objects.equals(result.getEventId(), row.getEventId())
                        && Objects.equals(result.getFingerprint(), row.getFingerprint())
                        && Objects.equals(result.getCorrectionId(), row.getCorrectionId())
                        && Objects.equals(result.getWmsNoticeId(), row.getWmsNoticeId())
                        && Objects.equals(result.getFactoryCode(), row.getFactoryCode())
                        && Objects.equals(result.getMesTaskId(), row.getMesTaskId())
                        && result.getReversedQuantity() != null && row.getReversedQuantity() != null
                        && result.getReversedQuantity().compareTo(row.getReversedQuantity()) == 0
                        && Objects.equals(result.getSourceMesInboundRequestId(), row.getSourceMesInboundRequestId())
                        && Objects.equals(result.getMesReceiptId(), row.getMesReceiptId())
                        && result.getAcceptedTime() != null,
                "MES成品实物红冲永久回执内容异常");
        return result;
    }

    /** 后台投递继承原仓库事件的租户和工厂，按同一组织读写永久回执。 */
    private String currentFactory() {
        Long tenant = TenantContextHolder.getTenantId();
        String factory = FactoryContextHolder.getFactoryCode();
        require(tenant != null && tenant > 0 && !Boolean.TRUE.equals(TenantContextHolder.getTenantSkip())
                && StrUtil.isNotBlank(factory), "红冲回写缺少实际租户或工厂");
        return factory;
    }

    private BigDecimal zero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private void require(boolean value, String message) {
        if (!value) {
            throw new CheckedException(message);
        }
    }

}
