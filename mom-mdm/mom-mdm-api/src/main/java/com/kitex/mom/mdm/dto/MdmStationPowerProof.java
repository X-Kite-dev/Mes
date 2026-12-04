package com.kitex.mom.mdm.dto;

import java.time.LocalDateTime;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 设备状态事务中保存的工站开机事实。主键以文本传输，工厂与人员来自当前身份。
 * @param requestId 原开机请求号
 * @param arrangeId 原派工主键
 * @param worksiteCode 原工位
 * @param deviceCode 已开机设备
 * @param moldCode 本次占用的模具，单机为空
 * @param deviceTaskId TPM 当次提交的设备点检任务主键，其办结状态由 TPM 核实
 * @param moldTaskId 模具点检任务主键，单机为空
 * @param appliedAt MDM 登记本次实物状态变更的时间
 */
@Schema(description = "工站设备状态变更凭证")
public record MdmStationPowerProof(
        @Schema(description = "原工站开机请求号") String requestId,
        @Schema(description = "原派工主键") String arrangeId,
        @Schema(description = "本次开机的工位编码") String worksiteCode,
        @Schema(description = "设备编码") String deviceCode,
        @Schema(description = "上机模具编码，单机开机时为空") String moldCode,
        @Schema(description = "原设备点检任务主键") String deviceTaskId,
        @Schema(description = "原模具点检任务主键，单机开机时为空") String moldTaskId,
        @Schema(description = "原实物状态登记时间") LocalDateTime appliedAt) {
}
