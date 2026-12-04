package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 作业员按原号回读的工站开机结果，各阶段只反映所属模块已提交的事实。
 * @param requestId 原请求号
 * @param arrangeId 原派工主键文本
 * @param worksiteCode 原工位
 * @param deviceCode 原设备
 * @param moldCode 原模具编码，单机为空
 * @param outcome REGISTERED 已受理、MDM_APPLIED 实物已登记、TPM_APPLIED 点检已办结、
 *                STARTED 工站已登记、ALREADY_RUNNING 此前已运行、REJECTED 点检拒绝、HISTORY_RECORDED 原开机履历已补登
 * @param recordId 本次实际新增的工站记录主键文本
 * @param deviceTaskId 状态事务记录的设备点检主键文本
 * @param moldTaskId 状态事务记录的模具点检主键文本
 * @param message 办理拒绝原因或原点检履历的核对提示
 */
@Schema(description = "工站开机原请求核对")
public record MesStationPowerStatus(
        @Schema(description = "原工站开机请求号") String requestId,
        @Schema(description = "原派工主键") String arrangeId,
        @Schema(description = "本次开机的工位编码") String worksiteCode,
        @Schema(description = "设备编码") String deviceCode,
        @Schema(description = "上机模具编码，单机开机时为空") String moldCode,
        @Schema(description = "已受理、实物已登记、点检已办结、工站已登记、此前已运行、点检拒绝或历史已补登") String outcome,
        @Schema(description = "本次新增的工站记录主键，未新增时为空") String recordId,
        @Schema(description = "原设备点检任务主键") String deviceTaskId,
        @Schema(description = "原模具点检任务主键，单机开机时为空") String moldTaskId,
        @Schema(description = "点检拒绝原因或核对提示") String message) {
}
