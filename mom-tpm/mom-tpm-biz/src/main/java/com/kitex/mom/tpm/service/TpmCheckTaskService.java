package com.kitex.mom.tpm.service;

import com.kitex.mom.tpm.dto.TpmStationPowerObservation;
import com.kitex.mom.tpm.dto.TpmStationPowerOriginal;
import com.baomidou.mybatisplus.extension.service.IService;
import com.kitex.mom.tpm.dto.DeviceChangeMoldDto;
import com.kitex.mom.tpm.dto.DeviceCheckTaskStartDto;
import com.kitex.mom.tpm.dto.TpmCheckTaskDTO;
import com.kitex.mom.tpm.entity.TpmCheckTaskEntity;

import java.util.List;
import java.util.Map;

/** 点巡检任务建单、结果判定及生产封锁处置。 */
public interface TpmCheckTaskService extends IService<TpmCheckTaskEntity> {

    /** 按实际人员、工厂和工站原号查回机模状态与点检凭据。 */
    TpmStationPowerObservation observeStationPower(String requestId);

    /** 读取原实物时间及全部原点检明细。缺少实物或点检办理依据时拒绝用于补登。 */
    TpmStationPowerOriginal stationPowerOriginal(String requestId);


    TpmCheckTaskEntity getTaskById(Long id);

    Boolean handle(TpmCheckTaskEntity tpmCheckTask);

	/** 按任务主键读取已落账的解除请求号，供提交后或响应丢失时核对。 */
	TpmCheckTaskDTO.ReleaseState releaseState(Long taskId);

	/** 按原任务实际组织和设备分页读取已完成维修单，只返回解除岗位选单所需的字段。 */
	TpmCheckTaskDTO.ReleaseRepairs releaseRepairs(Long taskId, String keyword, int page);

	/** 按原任务和解除请求核实名、维修依据和证据，同一解除人的同号同文可重查原结果。 */
    Boolean releaseBlock(TpmCheckTaskDTO.ReleaseCommand command);

    Boolean addTask(String deviceCode);

    Boolean assign(List<Long> ids, String handlePersonCode, String handlePersonName);

    Map<String, Object> start(DeviceCheckTaskStartDto startDto);

    Boolean changeMold(DeviceChangeMoldDto moldDto);


}
