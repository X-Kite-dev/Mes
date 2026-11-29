package com.kitex.mom.tpm.dto;

import com.kitex.mom.tpm.entity.TpmCheckTaskDetailsEntity;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

/** 设备开机与换模的现场点检及来源。 */
@Data
public class DeviceCheckTaskStartDto {


    /** 工站在首次提交前产生的 UUID，供 MES、TPM 和 MDM 核对同一次开机。 */
    @Schema(description = "原工站开机请求号")
    private String powerRequestId;

    /** PAD 查看设备时选定的活动派工主键，独立设备开机沿用原合同。 */
    @Schema(description = "工站设备页所选派工主键")
    private Long sourceArrangeId;

    /** 选定派工时的班次编码，核对旧页面是否仍属于该班。 */
    @Schema(description = "设备派工的班次编码")
    private String sourceShiftCode;

    /** 选定派工时的车间编码，与实际接收工位一并核对。 */
    @Schema(description = "设备派工的车间编码")
    private String sourceWorkshopCode;

    /** MES 从当前工厂、工位与设备的原绑定读取，用于核对暂停后沿原模具复开。 */
    @Schema(description = "MES 已核实的原工位模具编码")
    private String boundMoldCode;

    @Schema(description = "设备编码")
    private String deviceCode;

    @Schema(description = "设备 - 任务明细")
    private List<TpmCheckTaskDetailsEntity> deviceDetailsList;


    @Schema(description = "模具编码")
    private String moldCode;


    @Schema(description = "模具 - 任务明细")
    private List<TpmCheckTaskDetailsEntity> moldDetailsList;

    @Schema(description = "换模")
    private Boolean changeMold;

    @Schema(description = "MES换型执行账ID；换模必须先开始计时再提交完成")
    private Long changeoverExecutionId;

    @Schema(description = "工作中心")
    private String worksiteCode;

    /**
     * 物理换型必须与只读观察时的组织核对；普通设备开机保持原契约。
     */
    @Schema(description = "换型观察时租户ID文本")
    private String expectedTenantId;

    /**
     * 仅核对，不改变认证工厂。
     */
    @Schema(description = "换型观察时工厂编码")
    private String expectedFactoryCode;

    /**
     * 物理换型当前执行人的真实用户ID。
     */
    @Schema(description = "换型观察时实名用户ID文本")
    private String expectedActorUserId;
}
