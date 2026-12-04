package com.kitex.mom.tpm.dto;

import com.kitex.mom.tpm.entity.TpmCheckTaskDetailsEntity;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.List;

/** MES 凭同一工站原号补记历史时读取的实物登记时间和已办结的冻结检项。 */
@Schema(description = "工站开机补登原件")
public record TpmStationPowerOriginal(
        @Schema(description = "对应原工站请求及已核实的点检主键") TpmStationPowerObservation source,
        @Schema(description = "MDM 登记原实物状态的时间") LocalDateTime appliedAt,
        @Schema(description = "原设备点检快照") Inspection device,
        @Schema(description = "原模具点检快照，单机开机时为空") Inspection mold) {

    /** 设备名称和检项均取自当次点检任务。 */
    public record Inspection(
            @Schema(description = "当时的实物名称") String name,
            @Schema(description = "原任务冻结的标准、实测结果及判定") List<TpmCheckTaskDetailsEntity> items) {
    }
}
