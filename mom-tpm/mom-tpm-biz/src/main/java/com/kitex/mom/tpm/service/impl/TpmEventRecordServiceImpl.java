package com.kitex.mom.tpm.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.kitex.common.core.exception.CheckedException;
import lombok.RequiredArgsConstructor;
import java.util.List;
import com.kitex.mom.tpm.entity.TpmEventRecordEntity;
import com.kitex.mom.tpm.mapper.TpmEventRecordMapper;
import com.kitex.mom.tpm.service.TpmEventRecordService;
import org.springframework.stereotype.Service;

/**
 * TPM设备事件记录表
 *
 * @author kitex
 * @date 2025-03-18 10:07:01
 */
@Service
@RequiredArgsConstructor
public class TpmEventRecordServiceImpl extends ServiceImpl<TpmEventRecordMapper, TpmEventRecordEntity> implements TpmEventRecordService {

    private final TpmInspectionAccess inspectionAccess;

    @Override
    public List<TpmEventRecordEntity> forDevice(String deviceCode) {
        if (StrUtil.isBlank(deviceCode)) {
            throw new CheckedException("请选择设备查看履历");
        }
        return list(historyScope().eq(TpmEventRecordEntity::getDeviceCode, deviceCode));
    }

    @Override
    public Page<TpmEventRecordEntity> history(Page<TpmEventRecordEntity> page, TpmEventRecordEntity filters) {
        return page(page, historyScope()
                .eq(StrUtil.isNotBlank(filters.getDeviceCode()), TpmEventRecordEntity::getDeviceCode, filters.getDeviceCode())
                .eq(StrUtil.isNotBlank(filters.getDeviceName()), TpmEventRecordEntity::getDeviceName, filters.getDeviceName())
                .eq(StrUtil.isNotBlank(filters.getEventSource()), TpmEventRecordEntity::getEventSource, filters.getEventSource()));
    }

    /** 历史事件按原工厂展示，新写入的 TPI 开机事件再以原任务证明实际租户和设备。 */
    private LambdaQueryWrapper<TpmEventRecordEntity> historyScope() {
        var scope = inspectionAccess.current(false);
        return new LambdaQueryWrapper<TpmEventRecordEntity>()
                .eq(TpmEventRecordEntity::getFactoryCode, scope.factory())
                .apply("""
                        (event_source IS DISTINCT FROM 'power_on' OR event_code IS NULL OR event_code NOT LIKE 'TPI-%'
                         OR EXISTS (SELECT 1 FROM mom_tpm.tpm_check_task t
                            WHERE t.tenant_id = {0} AND t.factory_code = {1} AND t.device_code = tpm_event_record.device_code
                              AND t.del_flag = '0' AND t.source = 'power' AND t.state = '3'
                              AND concat('TPI-', t.id) = tpm_event_record.event_code))
                        """, scope.tenant(), scope.factory())
                .orderByDesc(TpmEventRecordEntity::getOccurredAt, TpmEventRecordEntity::getId);
    }
}
