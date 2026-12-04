package com.kitex.mom.mes.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.kitex.mom.mes.serialization.MesNativeQuantitySerializer;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 工单实时进度
 *
 * @author kitex
 * since 2025-04-07
 */
@Data
public class MesTaskProcessVO {

    /** 工单编码。 */
    private String taskCode;

    /** 兼容旧看板的数量进度描述。 */
    private String status;

    /** 工单实际执行状态，直接取原工单。 */
    private String statusCode;

    /** 完成量与正计划量的百分比，缺有效原数量时为空，超额完成时可大于 100。 */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    @JsonSerialize(using = MesNativeQuantitySerializer.class)
    private BigDecimal progress;

    /** 兼容旧看板的计划量，缺量时按原协议返回零。 */
    private BigDecimal allNum;

    /** 原工单计划数量，按工单产品单位计量。缺有效原数量时为空。 */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    @JsonSerialize(using = MesNativeQuantitySerializer.class)
    private BigDecimal plannedNum;

    /** 原工单已记录的完成数量，按工单产品单位计量。缺有效原数量时为空。 */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    @JsonSerialize(using = MesNativeQuantitySerializer.class)
    private BigDecimal completedNum;
}
