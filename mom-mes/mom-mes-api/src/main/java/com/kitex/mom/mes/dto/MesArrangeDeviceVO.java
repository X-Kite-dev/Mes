package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

/**
 * 工站派工的设备、可用模具和当前绑定。多份派工时先返回候选，按派工主键读取设备。
 *
 * @author kitex
 * @since 2025-03-01
 */
@Data
public class MesArrangeDeviceVO {

    /**
     * 已在本班本工位接收的派工，按原号选择具体作业。
     * @param id 派工主键文本
     * @param code 派工编码
     * @param deviceCode 计划设备编码，未分配时可空
     */
    public record Candidate(String id, String code, String deviceCode) { }

    /** 当前工站可核对的活动派工。 */
    @Schema(description = "当前工位可选派工")
    private List<Candidate> candidates;

    /** 已选派工主键文本，多份候选尚未选择时为空。 */
    @Schema(description = "已选派工主键文本")
    private String arrangeId;

    /** 所选派工编码。 */
    @Schema(description = "所选派工编码")
    private String arrangeCode;

    /** 派工所属生产工单编码。 */
    @Schema(description = "派工所属生产工单编码")
    private String taskCode;

    /** 派工所属工序任务编码。 */
    @Schema(description = "派工所属工序任务编码")
    private String produceTaskCode;

    /** 派工计划设备编码，未指定时为空。 */
    @Schema(description = "派工计划设备编码，未指定时为空")
    private String deviceCode;

    /** 当前设备名称。 */
    @Schema(description = "当前设备名称")
    private String deviceName;

    /** 设备分类编码。 */
    @Schema(description = "设备分类编码")
    private String deviceClassCode;

    /** 设备分类名称。 */
    @Schema(description = "设备分类名称")
    private String deviceClassName;

    /** 设备主档位置。 */
    @Schema(description = "设备主档位置")
    private String deviceLocation;

    /** 设备可用状态。 */
    @Schema(description = "设备可用状态")
    private String deviceUsable;

    /** 设备当前业务运行状态。 */
    @Schema(description = "设备当前业务运行状态")
    private String deviceState;

    /** 设备主档启停状态，1 启用、0 停用。 */
    @Schema(description = "设备主档启停状态，1 启用、0 停用")
    private Integer deviceStatus;

    /** 设备主档主键。 */
    @Schema(description = "设备主档主键")
    private Long deviceId;

    /** 设备所属组织标识。 */
    @Schema(description = "设备所属组织标识")
    private Long deviceOrgId;

    /** 所选实际工位已绑定的模具编码。 */
    @Schema(description = "所选实际工位已绑定的模具编码")
    private String modelCode;

    /** 所选实际工位已绑定的模具名称。 */
    @Schema(description = "所选实际工位已绑定的模具名称")
    private String modelName;

    /** 本设备是否配置模具关系，1 有、0 无。 */
    @Schema(description = "本设备是否配置模具关系，1 有、0 无")
    private String deviceMoldRela;

    /** 本设备可选模具清单。 */
    @Schema(description = "本设备可选模具清单")
    private List<MesUsableMoldDTO> moldList;
}
