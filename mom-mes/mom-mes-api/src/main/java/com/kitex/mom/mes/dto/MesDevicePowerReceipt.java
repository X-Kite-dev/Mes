package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 工站设备操作的业务回执。
 * @param deviceCode 当前工位的设备编码
 * @param worksiteCode 实际办理工位
 * @param outcome STARTED 本次开机、ALREADY_RUNNING 已在运行、MOLD_CHANGED 已换模
 * @param requestId 原工站请求号，旧开机或换模接口可空
 * @param arrangeId 原派工主键文本，旧开机或换模接口可空
 * @param recordId 本次新增的工站操作记录主键，已在运行时为空
 */
public record MesDevicePowerReceipt(
        @Schema(description = "设备编码") String deviceCode,
        @Schema(description = "实际工位") String worksiteCode,
        @Schema(description = "本次操作结果") String outcome,
        @Schema(description = "本次新增的操作记录主键") String recordId,
        @Schema(description = "原开机请求号") String requestId,
        @Schema(description = "原派工主键") String arrangeId) {

    /** 旧版接口继续返回工位和实际业务结果。 */
    public MesDevicePowerReceipt(String deviceCode, String worksiteCode, String outcome, String recordId) {
        this(deviceCode, worksiteCode, outcome, recordId, null, null);
    }
}
