package com.kitex.mom.mes.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.kitex.mom.mes.serialization.MesNativeQuantitySerializer;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 工序进程
 *
 * @author kitex
 * @since 2025-04-14
 */
@Data
public class RouteProcessDTO {

    /** 原工序任务主键，传输时保留雪花 ID 精度。 */
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    @Schema(description = "原工序任务主键")
    private Long produceTaskId;

    /** 工序任务的实际租户。 */
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    @Schema(description = "实际租户主键")
    private Long tenantId;

    /** 工序任务的实际工厂编码。 */
    @Schema(description = "实际工厂编码")
    private String factoryCode;

    @Schema(description = "工序任务编码")
    private String produceTaskCode;

    @Schema(description = "工单编码")
    private String taskCode;

    @Schema(description = "物料编码")
    private String matCode;

    @Schema(description = "物料名称")
    private String matName;

    @Schema(description = "物料规格")
    private String matSpec;

    @Schema(description = "工作中心编码")
    private String worksiteCodes;

    @Schema(description = "工作中心")
    private String worksiteNames;

    /** 原工序任务累计完成量，按工序执行量口径；未记录时为空。 */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    @JsonSerialize(using = MesNativeQuantitySerializer.class)
    @Schema(description = "原工序完成量，缺失时为空")
    private BigDecimal finishNum;

    /** 原工序任务的需求量。未知时为空，真实零值与缺量分开。 */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    @JsonSerialize(using = MesNativeQuantitySerializer.class)
    @Schema(description = "工序需求量，完成率使用的原分母")
    private BigDecimal noticeNum;

    @Schema(description = "工序编码")
    private String processCode;

    @Schema(description = "工序名称")
    private String processName;

    @Schema(description = "实际任务冻结的路线节点，历史允许为空")
    private String sourceRouteNodeCode;

    @Schema(description = "完整执行图协议；不能仅由节点编码推断")
    private String routeExecutionSchemaVersion;

    @Schema(description = "冻结前序节点CSV")
    private String predecessorNodeCodes;

    @Schema(description = "冻结后序节点CSV")
    private String successorNodeCodes;

    @Schema(description = "未释放的前序节点CSV，旧合同为空")
    private String blockingPredecessorNodeCodes;

    @Schema(description = "工序状态")
    private String status;

    @Schema(description = "直接前置工序编码，多个逗号分隔")
    private String predecessorCodes;

    @Schema(description = "直接后置工序编码，多个逗号分隔")
    private String successorCodes;

    @Schema(description = "全部直接前置工序是否已完成")
    private Boolean readyToStart;

    @Schema(description = "尚未完成或缺失的前置工序")
    private String blockingPredecessorCodes;

    private Boolean overlapEnabled;
    private BigDecimal transferBatchQuantity;

    /** 完成量除以正需求量所得的百分比。缺原数据时为空，超额完工可大于 100。 */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    @JsonSerialize(using = MesNativeQuantitySerializer.class)
    @Schema(description = "实际完成率，数量不足以计算时为空")
    private BigDecimal percent;

}
