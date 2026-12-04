package com.kitex.mom.mes.service.impl;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTerminalExecutionCommandEntity;
import com.kitex.mom.mes.mapper.MesTerminalExecutionCommandMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * 跨端未决占用保护，只依赖永久账持久层，避免领域服务循环引用。
 * 只有服务端原执行范围能进入自己的占用。正轮完工恢复须先登记同事务权威。
 */
@Component
@RequiredArgsConstructor
public class MesTerminalExecutionGuard {
    private final MesTerminalExecutionCommandMapper mapper;
    private final ThreadLocal<Permit> current = new ThreadLocal<>();
    private final ThreadLocal<AtomicBoolean> remoteWriteObserver = new ThreadLocal<>();

    /**
     * 在原入口已经取得稳定工单锁/派工行锁之后调用。安全控制暂停不调用此门。
     */
    public void assertUnoccupied(MesTaskArrangeEntity arrange) {
        var rows = mapper.pending(arrange.getTenantId(), arrange.getFactoryCode(), arrange.getId());
        if (rows.isEmpty()) {
            return;
        }
        Permit permit = current.get();
        if (rows.size() == 1 && permit != null && permit.pendingStatus().equals(rows.get(0).getStatus())
                && Objects.equals(rows.get(0).getId(), permit.command().getId())
                && Objects.equals(rows.get(0).getActorId(), permit.command().getActorId())
                && Objects.equals(rows.get(0).getFactoryCode(), permit.command().getFactoryCode())
                && Objects.equals(rows.get(0).getTenantId(), permit.command().getTenantId())
                && Objects.equals(rows.get(0).getArrangeId(), permit.command().getArrangeId())) {
            return;
        }
        throw new CheckedException("该派工存在移动执行未决原号，请查询原回执；不得另号执行或用当前状态销账");
    }

    /**
     * 仅移动执行服务在锁内建立，退出必清理；禁止嵌套或异步传递。
     */
    public <T> T execute(MesTerminalExecutionCommandEntity command, AtomicBoolean remoteRisk, Supplier<T> action) {
        return execute(new Permit(command, "EXECUTING", remoteRisk), action);
    }

    /** 仅原完工恢复事务有权使用已锁定的 UNKNOWN 原占用。 */
    <T> T recoverFinish(MesTerminalExecutionCommandEntity command, AtomicBoolean remoteRisk, Supplier<T> action) {
        if (!"FINISH".equals(command.getAction()) || !"UNKNOWN".equals(command.getStatus())) {
            throw new CheckedException("原命令不属于待核对的正轮完工");
        }
        if (!Boolean.TRUE.equals(mapper.captureRecovery(command.getTenantId(), command.getFactoryCode(), command.getId()))) {
            throw new CheckedException("无法核实原号的正轮完工恢复依据");
        }
        return execute(new Permit(command, "UNKNOWN", remoteRisk), action);
    }

    private <T> T execute(Permit permit, Supplier<T> action) {
        if (current.get() != null) {
            throw new CheckedException("移动执行上下文禁止嵌套");
        }
        current.set(permit);
        try {
            return action.get();
        } finally {
            current.remove();
        }
    }

    /**
     * 在生产远端写之前标记，即使远端异常/空回执被旧逻辑吞掉也不能判定安全回滚。
     */
    public void beforeProductionRemoteWrite() {
        Permit permit = current.get();
        if (permit != null) {
            permit.remoteRisk().set(true);
        }
        AtomicBoolean observer = remoteWriteObserver.get();
        if (observer != null) {
            observer.set(true);
        }
    }

    /** 观察同步事务中的既有远端写入边界，不设置移动原号的占用许可。 */
    <T> T observeRemoteWrites(AtomicBoolean attempted, Supplier<T> transaction) {
        if (remoteWriteObserver.get() != null) {
            throw new CheckedException("当前生产事务已在观察远端结算");
        }
        remoteWriteObserver.set(attempted);
        try {
            return transaction.get();
        } finally {
            remoteWriteObserver.remove();
        }
    }

    /**
     * 用于收紧旧返工回传吞异常行为，仅影响本移动执行事务。
     */
    public boolean isMobileExecution() {
        return current.get() != null;
    }

    private record Permit(MesTerminalExecutionCommandEntity command, String pendingStatus, AtomicBoolean remoteRisk) {
    }
}
