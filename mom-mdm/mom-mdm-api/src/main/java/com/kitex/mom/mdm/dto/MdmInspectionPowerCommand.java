package com.kitex.mom.mdm.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * TPM 完成点检后提交的实物状态变更。一张命令可为单机开机、带模开机或更换模具。
 * @param device 设备开机时的来源快照，换模时为空
 * @param mount 即将占用的模具快照，单机开机时为空
 * @param station 原工站请求与已判定的点检任务，独立点检和换模时为空
 * @param unmount 换模时释放的原模具快照
 */
public record MdmInspectionPowerCommand(
        @Schema(description = "开机设备") Resource device,
        @Schema(description = "上机模具") Resource mount,
        @Schema(description = "换下的原模具") Resource unmount,
        @Schema(description = "原工站开机请求") Station station) {

    /** 独立开机和换模沿用原合同。 */
    public MdmInspectionPowerCommand(Resource device, Resource mount, Resource unmount) {
        this(device, mount, unmount, null);
    }

    /**
     * 工站开机的原始身份，由 MES 提供派工和工位，TPM 填入实际办理的点检任务。
     * @param requestId 作业员提交前取得的原请求号
     * @param arrangeId 原派工主键
     * @param worksiteCode 实际工位编码
     * @param deviceTaskId 设备点检任务主键
     * @param moldTaskId 带模开机的模具点检任务主键，单机为空
     */
    public record Station(
            @Schema(description = "原工站开机请求号") String requestId,
            @Schema(description = "原派工主键") Long arrangeId,
            @Schema(description = "本次开机的工位编码") String worksiteCode,
            @Schema(description = "原设备点检任务主键") Long deviceTaskId,
            @Schema(description = "原模具点检任务主键，单机开机时为空") Long moldTaskId) {
    }

    /**
     * 点检读取的同厂实物及预期起点，主数据在此后变化时整组拒绝。
     * @param id 实物档案主键
     * @param code 实物档案编码
     * @param state 点检时的设备状态
     * @param usable 点检时的设备可用标记
     */
    public record Resource(
            @Schema(description = "实物主键") Long id,
            @Schema(description = "实物编码") String code,
            @Schema(description = "原运行状态") String state,
            @Schema(description = "原可用标记") String usable) {
    }
}
