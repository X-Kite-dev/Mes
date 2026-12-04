package com.kitex.mom.mes.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 生产报工-不合格品填报
 *
 * @author kitex
 * @since 2025-05-13
 */
@Data
public class MesTaskReportUnqualifiedVO {

    @Schema(description = "不合格上报请求唯一号，用于网络重试幂等", maxLength = 64)
    private String requestId;

    /**
     * 声明不等于新增耗料；只有本次尚未耗用的实际投料才明确选FEED。
     */
    @Schema(description = "不良耗料方式：省略/NONE只声明，FEED同本次新不良登记实际投料耗用")
    private String materialAccountingMode;

    @Schema(description = "流转码/条码")
    private String transferCode;

    @Schema(description = "不合格数量")
    private BigDecimal unPassNum;

    @Schema(description = "不合格类型")
    private String unqualifiedType;

    @Schema(description = "派工单号")
    private String arrangeCode;

    @Schema(description = "任务单号")
    private String taskCode;

    @Schema(description = "工序任务单号")
    private String produceTaskCode;

    @Schema(description = "物料编码")
    private String matCode;

    @Schema(description = "物料名称")
    private String matName;

    @Schema(description = "物料规格")
    private String matSpec;

    @Schema(description = "类型 手动 自动")
    private String type;

    /**
     * 本人选择的实际委外前序签收原件。数组项的 transferId 和 quantity 均为文本，数量按原物料基本单位。
     * 仅当前租户工厂、当前派工及其实际工位的原件有效；无委外前序时为空。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "委外签收原件选择的 JSON 数组原文，每项包含文本 transferId 和 quantity")
    private String outsourceSourcesJson;

}
