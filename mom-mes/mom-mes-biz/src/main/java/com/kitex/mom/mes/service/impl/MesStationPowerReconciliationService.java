package com.kitex.mom.mes.service.impl;

import cn.hutool.json.JSONUtil;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.dto.MesDevicePowerReceipt;
import com.kitex.mom.mes.dto.MesStationPowerStatus;
import com.kitex.mom.mes.entity.MesTaskDeviceRecordEntity;
import com.kitex.mom.mes.mapper.MesChangeoverExecutionMapper;
import com.kitex.mom.mes.service.MesTaskDeviceRecordService;
import com.kitex.mom.tpm.api.feign.RemoteDeviceCheckService;
import com.kitex.mom.tpm.dto.TpmStationPowerOriginal;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;

/** 在 MES 原事务已退出后凭原点检补记设备履历。补登时间和当时的实物时间分别保留。 */
@Service
@RequiredArgsConstructor
public class MesStationPowerReconciliationService {

    private final MesActualFactoryAccessService access;
    private final MesStationPowerJournal journal;
    private final MesChangeoverExecutionMapper deviceLock;
    private final RemoteDeviceCheckService inspections;
    private final MesTaskDeviceRecordService records;
    private final JdbcTemplate jdbc;

    /**
     * 本人回原工位补记一次已经发生的开机。与正常开机共用设备锁，取得锁后重读源请求。
     * 即使其后已换模、换班或更换派工，历史记录也只关联原请求中的设备、模具及点检。
     */
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public MesStationPowerStatus record(String requestId, String worksite) {
        String factory = access.require("write");
        var before = journal.recoverySource(requestId, worksite, factory, false);
        deviceLock.lockDevice(before.deviceCode());
        var source = journal.recoverySource(requestId, worksite, factory, true);
        if ("HISTORY_RECORDED".equals(source.outcome()) || "STARTED".equals(source.outcome())) {
            return source;
        }
        if (!"REGISTERED".equals(source.outcome())) {
            throw new CheckedException("该原请求没有可补登的开机操作");
        }
        var response = inspections.stationPowerOriginal(requestId);
        var original = response != null && response.isOk() ? response.getData() : null;
        verifyOriginal(source, original);
        var row = history(source, original, factory);
        if (!records.save(row) || row.getId() == null) {
            throw new CheckedException("工站记录保存失败，可按同一原号重新核对");
        }
        journal.finish(requestId, new MesDevicePowerReceipt(source.deviceCode(), worksite, "STARTED", row.getId().toString()));
        registerOrigin(source, original, row.getId(), factory);
        return journal.recoverySource(requestId, worksite, factory, false);
    }

    private void verifyOriginal(MesStationPowerStatus expected, TpmStationPowerOriginal original) {
        var source = original == null ? null : original.source();
        if (source == null || !source.inspectionCommitted() || original.appliedAt() == null
                || !expected.requestId().equals(source.requestId()) || !expected.arrangeId().equals(source.arrangeId())
                || !expected.worksiteCode().equals(source.worksiteCode()) || !expected.deviceCode().equals(source.deviceCode())
                || !Objects.equals(expected.moldCode(), source.moldCode())
                || !hasItems(original.device(), source.deviceTaskId())
                || (expected.moldCode() == null ? original.mold() != null || source.moldTaskId() != null
                        : !hasItems(original.mold(), source.moldTaskId()))) {
            throw new CheckedException("未取得此原请求已办结的设备、模具点检原件");
        }
    }

    /** 各检项都须属于返回的同一原任务，不按可能重复的显示任务号匹配。 */
    private boolean hasItems(TpmStationPowerOriginal.Inspection inspection, String taskId) {
        return taskId != null && taskId.matches("[1-9][0-9]{0,18}") && inspection != null
                && inspection.items() != null && !inspection.items().isEmpty()
                && inspection.items().stream().allMatch(item -> item != null && item.getTaskId() != null
                        && taskId.equals(item.getTaskId().toString()));
    }

    private MesTaskDeviceRecordEntity history(MesStationPowerStatus source, TpmStationPowerOriginal original, String factory) {
        var mold = original.mold();
        var row = new MesTaskDeviceRecordEntity()
                .setDeviceCode(source.deviceCode()).setDeviceName(original.device().name())
                .setDeviceDetails(JSONUtil.toJsonStr(original.device().items()))
                .setMoldCode(source.moldCode()).setMoldName(mold == null ? null : mold.name())
                .setMoldDetails(mold == null ? "[]" : JSONUtil.toJsonStr(mold.items()))
                .setWorksiteCode(source.worksiteCode()).setChangeMold(false)
                .setContent("补登开机，原实物登记时间 " + original.appliedAt() + "，原请求 " + source.requestId());
        row.setTenantId(TenantContextHolder.getTenantId());
        row.setFactoryCode(factory);
        return row;
    }

    /** 原派工和补登时的绑定均在 MES 同一条语句下取值。当前绑定只用于说明现状。 */
    private void registerOrigin(MesStationPowerStatus source, TpmStationPowerOriginal original, Long recordId, String factory) {
        var evidence = original.source();
        int inserted = jdbc.update("""
                INSERT INTO mom_mes.mes_station_power_reconciliation
                    (tenant_id, factory_code, request_id, actor_id, record_id, device_task_id, mold_task_id,
                     applied_at, dispatch_state, binding_state)
                SELECT r.tenant_id, r.factory_code, r.request_id, r.actor_id, ?, ?, ?, ?,
                       CASE WHEN a.del_flag <> '0' THEN 'ARCHIVED'
                            WHEN a.actual_worksite_code = r.worksite_code AND a.planned_device_code = r.device_code
                            THEN 'ORIGINAL_SITE' ELSE 'REASSIGNED' END,
                       CASE WHEN b.total = 0 THEN 'UNBOUND'
                            WHEN b.total = 1 AND b.matches = 1 THEN 'MATCHED' ELSE 'CHANGED' END
                FROM mom_mes.mes_station_power_request r
                JOIN mom_mes.mes_task_arrange a ON a.tenant_id = r.tenant_id AND a.factory_code = r.factory_code
                     AND a.id = r.arrange_id
                CROSS JOIN LATERAL (
                    SELECT count(*) AS total, count(*) FILTER (WHERE b.worksite_code = r.worksite_code
                        AND b.device_code = r.device_code AND nullif(btrim(b.mold_code),'') IS NOT DISTINCT FROM r.mold_code) AS matches
                    FROM mom_mes.mes_worksite_mold b
                    WHERE b.tenant_id = r.tenant_id AND b.factory_code = r.factory_code AND b.del_flag = '0'
                      AND (b.device_code = r.device_code OR b.mold_code = r.mold_code)
                ) b
                WHERE r.tenant_id = ? AND r.factory_code = ? AND r.actor_id = ? AND r.request_id = ?
                """, recordId, Long.valueOf(evidence.deviceTaskId()), evidence.moldTaskId() == null ? null : Long.valueOf(evidence.moldTaskId()),
                original.appliedAt(), TenantContextHolder.getTenantId(), factory, SecurityUtils.getUser().getId(), source.requestId());
        if (inserted != 1) {
            throw new CheckedException("当前工厂无法核对原派工，本次工站补登已撤回");
        }
    }
}
