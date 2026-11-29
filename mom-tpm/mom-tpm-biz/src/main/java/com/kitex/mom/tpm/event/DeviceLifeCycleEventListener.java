package com.kitex.mom.tpm.event;

import com.kitex.mom.tpm.entity.TpmEventRecordEntity;
import com.kitex.mom.tpm.service.TpmEventRecordService;
import lombok.AllArgsConstructor;
import com.kitex.common.core.exception.CheckedException;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** 在发布方事务中登记设备履历，保存失败时让上游明确收到失败。 */
@Component
@AllArgsConstructor
public class DeviceLifeCycleEventListener {
    private final TpmEventRecordService tpmEventRecordService;

    @EventListener(DeviceLifeCycleEvent.class)
    public void handlerDeviceLifeCycleEvent(DeviceLifeCycleEvent event) {
        TpmEventRecordEntity source = (TpmEventRecordEntity) event.getSource();
        if (!tpmEventRecordService.save(source)) {
            throw new CheckedException("设备履历保存失败，请核对原业务记录");
        }
    }

}
