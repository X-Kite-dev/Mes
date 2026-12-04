package com.kitex.mom.tpm.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 从 MDM 实物凭证定位 TPM 原点检的只读结果。
 * @param requestId 工站原请求号
 * @param arrangeId 原派工主键文本
 * @param worksiteCode 原工位
 * @param deviceCode 设备编码
 * @param moldCode 本次上机模具，单机为空
 * @param deviceTaskId 设备点检主键文本
 * @param moldTaskId 模具点检主键文本
 * @param inspectionCommitted 全部原点检及履历是否已在 TPM 提交
 */
@Schema(description = "工站开机的实物与点检原件")
public record TpmStationPowerObservation(
        @Schema(description = "原工站开机请求号") String requestId,
        @Schema(description = "原派工主键") String arrangeId,
        @Schema(description = "本次开机的工位编码") String worksiteCode,
        @Schema(description = "设备编码") String deviceCode,
        @Schema(description = "上机模具编码，单机开机时为空") String moldCode,
        @Schema(description = "原设备点检任务主键") String deviceTaskId,
        @Schema(description = "原模具点检任务主键，单机开机时为空") String moldTaskId,
        @Schema(description = "设备及本次涉及的模具是否均有已办结点检和开机履历") boolean inspectionCommitted) {
}
