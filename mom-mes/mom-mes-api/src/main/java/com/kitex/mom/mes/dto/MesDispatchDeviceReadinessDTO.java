package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 同一次读取中原派工的实际开工事实，以及 TPM 当前的设备检查结果。
 *
 * @param tenantId 原派工租户主键文本
 * @param factoryCode 原派工工厂
 * @param arrangeId 原派工主键文本
 * @param arrangeCode 原派工编号
 * @param taskCode 生产工单号
 * @param operationCode 实际工序任务号
 * @param dispatchStatus 派工当前执行状态
 * @param startedAt 派工记载的实际开工时间，尚无记录时为空
 * @param worksiteCode 已确认的实际工位，未接收时可空
 * @param deviceCode 派工锁定的设备编码，未指定时可空
 * @param deviceName 设备名称
 * @param deviceStateName 设备本次实查状态，查询未成功时可空
 * @param allowed 本次设备条件是否满足，正式开工时重新检查全部条件
 * @param reason 本次放行、阻断或未能核实的原因
 * @param checkedAt MES 发起本次核对的时间
 * @param repairOutput 最近一次维修停工及复产报工，仅向有权查看该派工报工的岗位返回
 * @param blockers TPM 返回的本厂本设备当前阻断单据
 */
@Schema(description = "派工设备开工条件")
public record MesDispatchDeviceReadinessDTO(String tenantId, String factoryCode, String arrangeId, String arrangeCode,
        String taskCode, String operationCode, String dispatchStatus, LocalDateTime startedAt, String worksiteCode,
        String deviceCode, String deviceName, String deviceStateName, boolean allowed, String reason,
        LocalDateTime checkedAt, List<Blocker> blockers, RepairOutput repairOutput) {

    /**
     * @param type TPM 单据类别，如 CHECK_BLOCK 或 REPAIR_TASK
     * @param id 原单主键文本，旧来源未登记时可空
     * @param code 原始任务号或保养计划名称
     * @param reason 本次核对时该来源仍阻断的原因
     */
    @Schema(description = "当前设备的阻断来源")
    public record Blocker(String type, String id, String code, String reason) {
    }

    /**
     * @param stoppedAt 最近一次原设备维修停工的时间
     * @param resumedAt 此次停工后，原派工首次恢复连续加工的时间
     * @param remaining 当前按派工冻结策略计算的可报数量，数量依据缺失时为空
     * @param firstReport 首笔有设备门回执且业务时间落在恢复加工时段内的原报工
     */
    @Schema(description = "原派工最近一次维修后的生产情况")
    public record RepairOutput(LocalDateTime stoppedAt, LocalDateTime resumedAt, String remaining,
            FirstReport firstReport) {
    }

    /**
     * @param id MES 原报工主键文本
     * @param checkedAt 原报工设备门核验通过的时间
     * @param reported 首笔登记数量
     * @param effective 同一报工在纠错后的当前有效数量
     * @param unit 原报工计量单位
     * @param status 原报工当前状态
     */
    @Schema(description = "复产后首笔可核报工")
    public record FirstReport(String id, LocalDateTime checkedAt, String reported, String effective, String unit,
            String status) {
    }
}
