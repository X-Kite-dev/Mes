package com.kitex.mom.mes.api.feign;

import com.kitex.common.core.util.R;
import com.kitex.common.feign.annotation.InternalCall;
import com.kitex.mom.mes.Constants;
import com.kitex.mom.mes.dto.MesAutoReportEventDTO;
import com.kitex.mom.mes.dto.MesAutoReportResultDTO;
import com.kitex.mom.mes.dto.MesMoldCycleDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

/**
 * IoT、设备网关或标准集成服务调用的MES自动报工契约。
 */
@FeignClient(contextId = "remoteMesAutoReportService", value = Constants.Name)
public interface RemoteMesAutoReportService {
    @InternalCall
    @PostMapping("/mesAutoReport/internal/event")
    R<MesAutoReportResultDTO> accept(@RequestBody MesAutoReportEventDTO event);

    @InternalCall
    @PostMapping("/mesAutoReport/internal/receipt")
    R<MesAutoReportResultDTO> receipt(@RequestBody MesAutoReportEventDTO event);

    /** 按原设备事件号保存或取回同一生产段的模次增量。 */
    @InternalCall
    @PostMapping("/mesMoldRun/internal/cycle-capture")
    R<MesMoldCycleDTO.Result> captureMoldCycles(@RequestBody MesMoldCycleDTO.Capture event);
}
