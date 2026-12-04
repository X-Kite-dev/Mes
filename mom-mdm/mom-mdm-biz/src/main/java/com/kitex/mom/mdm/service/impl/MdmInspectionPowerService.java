package com.kitex.mom.mdm.service.impl;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mdm.agent.service.MdmAgentActualScopeAccess;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mdm.dto.MdmStationPowerProof;
import com.kitex.mom.mdm.mapper.MdmStationPowerProofMapper;
import com.kitex.mom.mdm.dto.MdmInspectionPowerCommand;
import com.kitex.mom.mdm.dto.MdmInspectionPowerCommand.Resource;
import com.kitex.mom.mdm.entity.MdmDeviceEntity;
import com.kitex.mom.mdm.entity.MdmDevicePauseReceipt;
import com.kitex.mom.mdm.enums.DeviceStateEnum;
import com.kitex.mom.mdm.mapper.MdmDeviceMapper;
import com.kitex.mom.mdm.mapper.MdmDevicePauseReceiptMapper;
import com.kitex.mom.mdm.utils.DynamicRefreshUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.HashMap;
import java.util.Map;
import java.util.List;

/** 在实物主档的同一事务办理点检后的开机、上模和下模，避免一件实物成功而另一件失败。 */
@Service
@RequiredArgsConstructor
@Slf4j
public class MdmInspectionPowerService {

    private final MdmDeviceMapper devices;
    private final MdmDevicePauseReceiptMapper pauses;
    private final MdmStationPowerProofMapper stationProofs;
    private final MdmAgentActualScopeAccess access;

    /** 锁定当前授权工厂的全部实物并核对点检时的原状态。只更新运行状态和占用标记。 */
    @Transactional(rollbackFor = Exception.class)
    public void apply(MdmInspectionPowerCommand command) {
        String factory = FactoryContextHolder.getFactoryCode();
        access.require(factory, "write");
        Long tenant = TenantContextHolder.getTenantId();
        require(command != null && ((command.device() != null && command.unmount() == null)
                || (command.device() == null && command.mount() != null && command.unmount() != null)),
                "点检开机或换模的实物组合无效");
        Map<String, Resource> expected = new HashMap<>();
        add(expected, command.device());
        add(expected, command.mount());
        add(expected, command.unmount());
        var rows = devices.selectList(new LambdaQueryWrapper<MdmDeviceEntity>()
                .eq(MdmDeviceEntity::getTenantId, tenant).eq(MdmDeviceEntity::getFactoryCode, factory)
                .in(MdmDeviceEntity::getDeviceCode, expected.keySet()).orderByAsc(MdmDeviceEntity::getId)
                .last("FOR UPDATE"));
        require(rows.size() == expected.size(), "当前工厂的开机设备或模具不存在或编码重复");
        for (var row : rows) {
            Resource origin = expected.remove(row.getDeviceCode());
            require(origin != null && origin.id().equals(row.getId()) && Boolean.TRUE.equals(row.getStatus())
                    && origin.state().equals(row.getDeviceState()) && origin.usable().equals(row.getDeviceUsable()),
                    "设备或模具在点检后已变更，请核对原实物状态");
            boolean unmount = origin.equals(command.unmount());
            boolean mount = origin.equals(command.mount());
            if (unmount) {
                require(DeviceStateEnum.RUNNING.getCode().equals(origin.state()) && "0".equals(origin.usable()),
                        "原模具未在机占用，不能换下");
            } else {
                require(DeviceStateEnum.IDLE.getCode().equals(origin.state()) || DeviceStateEnum.PAUSE.getCode().equals(origin.state()),
                        "只有空闲或暂停实物可以点检开机");
                require("1".equals(origin.usable()) || (mount && command.device() != null
                        && retainedMold(tenant, factory, command.device(), origin)), "实物不可用或原机模占用无据");
            }
            String state = unmount ? DeviceStateEnum.IDLE.getCode() : DeviceStateEnum.RUNNING.getCode();
            String usable = mount ? "0" : "1";
            int changed = devices.update(null, new LambdaUpdateWrapper<MdmDeviceEntity>()
                    .eq(MdmDeviceEntity::getId, row.getId()).eq(MdmDeviceEntity::getTenantId, tenant)
                    .eq(MdmDeviceEntity::getFactoryCode, factory)
                    .set(MdmDeviceEntity::getDeviceState, state).set(MdmDeviceEntity::getDeviceUsable, usable));
            require(changed == 1, "设备或模具状态写入失败");
            row.setDeviceState(state);
            row.setDeviceUsable(usable);
        }
        if (command.station() != null) {
            // 凭证与全部实物更新共用事务。重复原号插入失败时，本次状态变更一起回滚。
            var station = command.station();
            require(command.device() != null && command.unmount() == null && canonicalRequest(station.requestId())
                    && station.arrangeId() != null && station.arrangeId() > 0 && StrUtil.isNotBlank(station.worksiteCode())
                    && station.deviceTaskId() != null && station.deviceTaskId() > 0
                    && ((command.mount() == null && station.moldTaskId() == null) || (command.mount() != null
                    && station.moldTaskId() != null && station.moldTaskId() > 0 && !station.deviceTaskId().equals(station.moldTaskId()))),
                    "工站点检来源不完整");
            require(stationProofs.record(tenant, factory, SecurityUtils.getUser().getId(), command) == 1,
                    "工站设备状态凭证保存失败");
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                for (var row : rows) {
                    try {
                        DynamicRefreshUtils.refreshMdm(row);
                    } catch (RuntimeException ex) {
                        log.warn("点检状态已提交，设备主档刷新通知失败，设备ID={}", row.getId(), ex);
                    }
                }
            }
        });
    }

    /** 只读取登录人员在实际工厂的当次状态提交。当前设备状态变化不影响历史凭证。 */
    public MdmStationPowerProof stationProof(String requestId) {
        String factory = FactoryContextHolder.getFactoryCode();
        access.require(factory, "read");
        require(canonicalRequest(requestId), "工站开机请求号无效");
        return stationProofs.find(TenantContextHolder.getTenantId(), factory, SecurityUtils.getUser().getId(), requestId);
    }

    private boolean canonicalRequest(String requestId) {
        return requestId != null && requestId.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    }

    /** 暂停与关机保留占用标记。仅同机同模、实物 ID 和停机后状态均相符时允许沿原占用复开。 */
    private boolean retainedMold(Long tenant, String factory, Resource device, Resource mold) {
        var receipt = pauses.selectOne(new LambdaQueryWrapper<MdmDevicePauseReceipt>()
                .eq(MdmDevicePauseReceipt::getTenantId, tenant).eq(MdmDevicePauseReceipt::getFactoryCode, factory)
                .and(query -> query.eq(MdmDevicePauseReceipt::getMoldCode, mold.code())
                        .or().eq(MdmDevicePauseReceipt::getDeviceCode, mold.code()))
                .orderByDesc(MdmDevicePauseReceipt::getId).last("LIMIT 1"));
        if (receipt == null || !device.code().equals(receipt.getDeviceCode()) || !mold.code().equals(receipt.getMoldCode())) {
            return false;
        }
        var evidence = JSONUtil.parseArray(receipt.getEvidenceJson());
        boolean sameDevice = false;
        boolean sameMold = false;
        for (int i = 0; i < evidence.size(); i++) {
            var item = evidence.getJSONObject(i);
            var after = item.getJSONObject("after");
            String mode = item.getStr("mode", "");
            if (after == null || !List.of("TRANSITION", "ALREADY_IDLE", "ALREADY_PAUSED").contains(mode)) {
                continue;
            }
            sameDevice |= device.id().toString().equals(after.getStr("id")) && device.code().equals(after.getStr("deviceCode"))
                    && device.state().equals(after.getStr("deviceState")) && device.usable().equals(after.getStr("deviceUsable"));
            sameMold |= mold.id().toString().equals(after.getStr("id")) && mold.code().equals(after.getStr("deviceCode"))
                    && mold.state().equals(after.getStr("deviceState")) && "0".equals(after.getStr("deviceUsable"));
        }
        return sameDevice && sameMold;
    }

    private void add(Map<String, Resource> expected, Resource resource) {
        if (resource != null) {
            require(resource.id() != null && resource.id() > 0 && StrUtil.isNotBlank(resource.code())
                    && StrUtil.isNotBlank(resource.state()) && StrUtil.isNotBlank(resource.usable())
                    && expected.putIfAbsent(resource.code(), resource) == null, "点检实物身份或原状态缺失、重复");
        }
    }

    private void require(boolean valid, String message) {
        if (!valid) {
            throw new CheckedException(message);
        }
    }
}
