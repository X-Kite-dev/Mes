package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.dto.MesDevicePowerReceipt;
import com.kitex.mom.mes.dto.MesStationPowerStatus;
import com.kitex.mom.tpm.api.feign.RemoteDeviceCheckService;
import com.kitex.mom.tpm.dto.DeviceCheckTaskStartDto;
import com.kitex.mom.tpm.dto.TpmStationPowerObservation;
import com.kitex.mom.tpm.entity.TpmCheckTaskDetailsEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/** 工站开机原号的受理、结果与只读核对。受理独立提交，最终成功与工位绑定、工站记录同事务。 */
@Service
@RequiredArgsConstructor
@Slf4j
public class MesStationPowerJournal {

    private final JdbcTemplate jdbc;
    private final MesActualFactoryAccessService access;
    private final RemoteDeviceCheckService inspections;

    private static final String SELECT_ORIGINAL = """
            SELECT r.request_id, r.arrange_id, r.worksite_code, r.device_code, r.mold_code, r.record_id, r.fingerprint,
                   CASE WHEN h.record_id IS NULL THEN r.outcome ELSE 'HISTORY_RECORDED' END AS outcome,
                   h.device_task_id, h.mold_task_id,
                   CASE WHEN h.record_id IS NULL THEN r.message ELSE concat('原开机登记 ', h.applied_at,
                       '，补登 ', h.recorded_at, '。', CASE h.dispatch_state WHEN 'ORIGINAL_SITE' THEN '派工仍在原工位'
                           WHEN 'ARCHIVED' THEN '原派工已归档' ELSE '原派工位置已变更' END, '，',
                       CASE h.binding_state WHEN 'MATCHED' THEN '当前机模绑定一致'
                           WHEN 'UNBOUND' THEN '当前无机模绑定' ELSE '当前机模绑定已变化' END) END AS message
            FROM mom_mes.mes_station_power_request r
            LEFT JOIN mom_mes.mes_station_power_reconciliation h
              ON h.tenant_id = r.tenant_id AND h.factory_code = r.factory_code AND h.request_id = r.request_id
             AND h.record_id = r.record_id
            WHERE r.tenant_id = ? AND r.factory_code = ? AND r.actor_id = ?
            """;

    private record Entry(MesStationPowerStatus status, String fingerprint) {
    }

    /** 发送 TPM 命令前永久占用原请求，重复原号不能发起第二次设备操作。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void claim(DeviceCheckTaskStartDto dto) {
        String factory = access.require("write");
        validate(dto);
        int rows = jdbc.update("""
                INSERT INTO mom_mes.mes_station_power_request
                    (tenant_id, factory_code, actor_id, request_id, arrange_id, worksite_code, device_code,
                     mold_code, fingerprint, outcome)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'REGISTERED')
                ON CONFLICT (tenant_id, factory_code, request_id) DO NOTHING
                """, TenantContextHolder.getTenantId(), factory, SecurityUtils.getUser().getId(), dto.getPowerRequestId(),
                dto.getSourceArrangeId(), dto.getWorksiteCode(), dto.getDeviceCode(), dto.getMoldCode(), fingerprint(dto));
        if (rows != 1) {
            throw new CheckedException("原开机请求已受理，请按原请求核对结果");
        }
    }

    /** 已完成请求可取原回执，即使派工此后已完工也不再执行。不同检项或人员不能认领原操作。 */
    public MesDevicePowerReceipt previous(DeviceCheckTaskStartDto dto, String factory) {
        validate(dto);
        Entry row = find(dto.getPowerRequestId(), factory);
        if (row == null) {
            return null;
        }
        var result = row.status();
        if (!row.fingerprint().equals(fingerprint(dto))) {
            throw new CheckedException("原开机请求已绑定另一份工站、实物或点检结果");
        }
        if (List.of("STARTED", "ALREADY_RUNNING", "HISTORY_RECORDED").contains(result.outcome())) {
            return new MesDevicePowerReceipt(result.deviceCode(), result.worksiteCode(), result.outcome(),
                    result.recordId(), result.requestId(), result.arrangeId());
        }
        throw new CheckedException("REJECTED".equals(result.outcome()) ? result.message() : "原开机请求已受理，请核对原回执");
    }

    /** 结果与实际 MES 操作共用一个事务。失败时保持已受理，不能按成功显示。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void finish(String requestId, MesDevicePowerReceipt result) {
        resolve(requestId, result.outcome(), result.recordId(), null);
    }

    /** TPM 已明确按检项封锁时留下拒绝原因，外层 MES 写事务回滚不抹掉这项办理结果。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void rejected(String requestId, String reason) {
        resolve(requestId, "REJECTED", null, StrUtil.maxLength(reason, 500));
    }

    private void resolve(String requestId, String outcome, String recordId, String reason) {
        int changed = jdbc.update("""
                UPDATE mom_mes.mes_station_power_request SET outcome = ?, record_id = ?, message = ?, resolved_at = localtimestamp
                WHERE tenant_id = ? AND factory_code = ? AND actor_id = ? AND request_id = ? AND outcome = 'REGISTERED'
                """, outcome, recordId == null ? null : Long.valueOf(recordId), reason, TenantContextHolder.getTenantId(),
                access.require("write"), SecurityUtils.getUser().getId(), requestId);
        if (changed != 1) {
            throw new CheckedException("开机原请求结果未登记，请核对原工站");
        }
    }

    /** 核对同一次开机的工站记录与点检主键。下游暂不可读时仍可查到本地已提交的工站记录。 */
    public MesStationPowerStatus observe(String requestId) {
        if (!validRequestId(requestId)) {
            throw new CheckedException("工站开机请求号无效");
        }
        Entry row = find(requestId, access.require("read"));
        if (row == null) {
            return null;
        }
        var original = row.status();
        if ("STARTED".equals(original.outcome())) {
            TpmStationPowerObservation inspection = null;
            try {
                inspection = proof(original);
            }
            catch (RuntimeException unavailable) {
                log.warn("工站开机已登记，点检原件读取失败，requestId={}", requestId, unavailable);
            }
            boolean verified = inspection != null && inspection.inspectionCommitted();
            return new MesStationPowerStatus(original.requestId(), original.arrangeId(), original.worksiteCode(),
                    original.deviceCode(), original.moldCode(), original.outcome(), original.recordId(),
                    verified ? inspection.deviceTaskId() : null, verified ? inspection.moldTaskId() : null,
                    verified ? null : "工站记录已确认，原点检履历暂未核实");
        }
        if (!"REGISTERED".equals(original.outcome())) {
            return original;
        }
        var proof = proof(original);
        if (proof == null) {
            return original;
        }
        return new MesStationPowerStatus(original.requestId(), original.arrangeId(), original.worksiteCode(),
                original.deviceCode(), original.moldCode(), proof.inspectionCommitted() ? "TPM_APPLIED" : "MDM_APPLIED",
                null, proof.deviceTaskId(), proof.moldTaskId(), null);
    }

    /** 仅在本次 MES 执行仍持有原派工、工位和设备锁时，凭已提交的机模点检完成本地记账。 */
    public boolean confirmedDuringCall(DeviceCheckTaskStartDto dto) {
        MesStationPowerStatus status = observe(dto.getPowerRequestId());
        return status != null && "TPM_APPLIED".equals(status.outcome());
    }

    private TpmStationPowerObservation proof(MesStationPowerStatus original) {
        R<TpmStationPowerObservation> response = inspections.observeStationPower(original.requestId());
        if (response == null || !response.isOk()) {
            throw new CheckedException("设备点检回执暂不可读，请保留原开机请求");
        }
        var proof = response.getData();
        if (proof != null && (!original.requestId().equals(proof.requestId()) || !original.arrangeId().equals(proof.arrangeId())
                || !original.worksiteCode().equals(proof.worksiteCode()) || !original.deviceCode().equals(proof.deviceCode())
                || !Objects.equals(original.moldCode(), proof.moldCode()))) {
            throw new CheckedException("实物凭证与工站原请求不符");
        }
        return proof;
    }

    /** 从新终端或原派工结束后仍可在同工位查最近 20 次本人请求。列表只读 MES，展开原号再核跨域事实。 */
    public List<MesStationPowerStatus> recent(String worksite) {
        if (StrUtil.isBlank(worksite) || worksite.length() > 100) {
            throw new CheckedException("请选择有效工位");
        }
        String factory = access.require("read");
        return jdbc.query(SELECT_ORIGINAL + """
                        AND r.worksite_code = ?
                        ORDER BY r.registered_at DESC, r.request_id DESC LIMIT 20
                        """, this::entry, TenantContextHolder.getTenantId(), factory, SecurityUtils.getUser().getId(),
                worksite).stream().map(Entry::status).toList();
    }

    /** 只允许原登录人员在原工位办理。调用者先锁设备再锁原请求，以与实时开机使用同一顺序。 */
    MesStationPowerStatus recoverySource(String id, String worksite, String factory, boolean lock) {
        if (!validRequestId(id) || StrUtil.isBlank(worksite)) {
            throw new CheckedException("请选择原工位开机请求");
        }
        String query = SELECT_ORIGINAL + " AND r.request_id = ? AND r.worksite_code = ?";
        var rows = jdbc.query(lock ? query + " FOR UPDATE OF r" : query, this::entry,
                TenantContextHolder.getTenantId(), factory, SecurityUtils.getUser().getId(), id, worksite);
        if (rows.isEmpty()) {
            throw new CheckedException("当前人员在此工位没有该开机原请求");
        }
        return rows.get(0).status();
    }

    private Entry find(String id, String factory) {
        var rows = jdbc.query(SELECT_ORIGINAL + " AND r.request_id = ?", this::entry,
                TenantContextHolder.getTenantId(), factory, SecurityUtils.getUser().getId(), id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private Entry entry(java.sql.ResultSet rs, int index) throws java.sql.SQLException {
        var status = new MesStationPowerStatus(rs.getString("request_id"), rs.getString("arrange_id"),
                rs.getString("worksite_code"), rs.getString("device_code"), rs.getString("mold_code"),
                rs.getString("outcome"), rs.getString("record_id"), rs.getString("device_task_id"),
                rs.getString("mold_task_id"), rs.getString("message"));
        return new Entry(status, rs.getString("fingerprint"));
    }

    private void validate(DeviceCheckTaskStartDto dto) {
        if (!validRequestId(dto.getPowerRequestId()) || dto.getSourceArrangeId() == null || dto.getSourceArrangeId() <= 0
                || Boolean.TRUE.equals(dto.getChangeMold())) {
            throw new CheckedException("工站开机须提供原派工和有效请求号，换模请使用换型执行账");
        }
    }

    private boolean validRequestId(String id) {
        return id != null && id.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    }

    /** 只摘要参与判定的现场输入。保留数组位置、空值和超长主键的文本表示。 */
    private String fingerprint(DeviceCheckTaskStartDto dto) {
        return MesFieldIdentityProofVerifier.sha256(JSONUtil.toJsonStr(Arrays.asList("STATION_POWER_V1", dto.getSourceArrangeId().toString(),
                dto.getSourceShiftCode(), dto.getSourceWorkshopCode(), dto.getWorksiteCode(), dto.getDeviceCode(),
                dto.getMoldCode(), items(dto.getDeviceDetailsList()), items(dto.getMoldDetailsList()))));
    }

    private List<List<String>> items(List<TpmCheckTaskDetailsEntity> details) {
        if (details == null) {
            return List.of();
        }
        return details.stream().map(row -> {
            if (row == null) {
                throw new CheckedException("工站点检明细不能为空");
            }
            return Arrays.asList(row.getItemCode(), row.getResult(), row.getRemark());
        }).toList();
    }
}
