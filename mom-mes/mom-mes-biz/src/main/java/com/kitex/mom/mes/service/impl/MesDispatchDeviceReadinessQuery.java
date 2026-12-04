package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.StrUtil;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.security.component.PermissionService;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.dto.MesDispatchDeviceReadinessDTO;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.service.MesDeviceGateService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.Objects;

/** 为工单与计划查看岗核对一张实际派工的设备条件，复用生产执行的实时设备门。 */
@Service
@RequiredArgsConstructor
public class MesDispatchDeviceReadinessQuery {

    private final MesStartPreparationDrilldownService dispatches;
    private final MesDeviceGateService devices;
    private final PermissionService permissions;
    private final MesDispatchRepairOutputReader repairOutputs;

    /** 原工厂、工单、工序及派工都匹配后才查询 TPM。读取不会开工或写入正式核验记录。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public MesDispatchDeviceReadinessDTO read(Long arrangeId, String arrangeCode, String taskCode, String operationCode) {
        var dispatch = dispatches.require(arrangeId, arrangeCode, taskCode);
        if (StrUtil.hasBlank(operationCode, arrangeCode, taskCode) || !operationCode.equals(dispatch.getProduceTaskCode())) {
            throw new CheckedException("所选工序与原派工不一致，请重新打开工单");
        }
        // 仅有开工权限的工站和移动作业员按正式开工的执行账号范围查看。
        boolean assigned = assignedToCurrentUser(dispatch);
        if (!permissions.hasPermission("mesTaskArrange:show")
                && !(permissions.hasPermission("mesProduceTask:start") && assigned)) {
            throw new CheckedException("仅可核对本人派工的设备条件");
        }
        var gate = devices.previewStart(dispatch);
        var blockers = gate.getUnavailableWindows().stream()
                .map(row -> new MesDispatchDeviceReadinessDTO.Blocker(row.getSourceType(),
                        Objects.toString(row.getSourceId(), null), row.getSourceCode(), row.getReason()))
                .toList();
        return new MesDispatchDeviceReadinessDTO(dispatch.getTenantId().toString(), dispatch.getFactoryCode(),
                dispatch.getId().toString(), dispatch.getCode(), dispatch.getTaskCode(), dispatch.getProduceTaskCode(),
                dispatch.getStatus(), dispatch.getStartTime(), dispatch.getActualWorksiteCode(), gate.getDeviceCode(),
                gate.getDeviceName(), gate.getDeviceStateName(), Boolean.TRUE.equals(gate.getAllowed()),
                gate.getMessage(), gate.getCheckTime(), blockers,
                canReadReports(assigned) ? repairOutputs.read(dispatch) : null);
    }

    private boolean canReadReports(boolean assigned) {
        return permissions.hasPermission("mesTaskReport:show")
                || (assigned && permissions.hasPermission("mesTaskReport:report", "mesStationPass:report"));
    }

    private boolean assignedToCurrentUser(MesTaskArrangeEntity dispatch) {
        var worker = SecurityUtils.getUser();
        return worker != null && StrUtil.isNotBlank(worker.getUsername())
                && Arrays.stream(StrUtil.blankToDefault(dispatch.getWorkerCode(), "").split(","))
                        .map(String::trim).anyMatch(worker.getUsername()::equals);
    }
}
