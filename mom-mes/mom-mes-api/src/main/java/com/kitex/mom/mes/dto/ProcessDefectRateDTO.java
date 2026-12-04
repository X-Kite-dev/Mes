package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;

/**
 * 工序不良率数据传输对象
 *
 * @author system
 * @since 2025-01-09
 */
@Data
@Schema(description = "按工序、节点、物料及原单位汇总所选建单期间工序任务的当前累计GOOD/NG，缺少依据时保留待核数量")
public class ProcessDefectRateDTO implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 工序ID
     */
    @Schema(description = "工序ID")
    private String processId;

    /**
     * 工序编码
     */
    @Schema(description = "工序编码")
    private String processCode;

    /**
     * 工序名称
     */
    @Schema(description = "工序名称")
    private String processName;

    /**
     * 工序描述
     */
    @Schema(description = "工序描述")
    private String processDescription;

	/** 稳定工程节点编码，历史工序缺失时为空。 */
	@Schema(description = "工程节点编码")
	private String routeNodeCode;

	/** 实际产出物料编码，历史工序缺失时为空。 */
	@Schema(description = "产出物料编码")
	private String materialCode;

	/** 工程原件与报工记录一致的计量单位，待核时为空。 */
	@Schema(description = "确认的报工计量单位")
	private String reportUnit;

	/** 本组缺单位、来源或数量依据的工序任务数。 */
	@Schema(description = "本组待核工序任务数")
	private long pendingTaskCount;

	/** 整个查询范围内的待核工序任务数，包含超出返回排名的任务。 */
	@Schema(description = "当前筛选范围的待核工序任务数")
	private long scopePendingTaskCount;

    /** 累计合格与不良报工之和，沿确认后的本组计量单位。 */
    @Schema(description = "累计合格与不良报工总量")
    private BigDecimal totalInspectionCount;

    /** 累计不良报工量，沿确认后的本组计量单位。 */
    @Schema(description = "累计不良报工量")
    private BigDecimal defectCount;

    /** 累计合格报工量，沿确认后的本组计量单位。 */
    @Schema(description = "累计合格报工量")
    private BigDecimal qualifiedCount;

    /**
     * 不良率（百分比）
     */
    @Schema(description = "不良率")
    private BigDecimal defectRate;

    /**
     * 不良率字符串（用于显示）
     */
    @Schema(description = "不良率字符串")
    private String defectRateStr;

    /**
     * 合格率（百分比）
     */
    @Schema(description = "合格率")
    private BigDecimal qualifiedRate;

    /**
     * 合格率字符串（用于显示）
     */
    @Schema(description = "合格率字符串")
    private String qualifiedRateStr;

    /**
     * 已确认比率的排名；缺证或没有分母时为空。
     */
    @Schema(description = "排名")
    private Integer ranking;

    /**
     * 主要不良类型
     */
    @Schema(description = "主要不良类型")
    private String mainDefectType;

    /**
     * 主要不良原因
     */
    @Schema(description = "主要不良原因")
    private String mainDefectReason;

    /**
     * 趋势标识（up/down/stable）
     */
    @Schema(description = "趋势标识")
    private String trendFlag;

    /**
     * 与上期对比变化百分比
     */
    @Schema(description = "与上期对比变化百分比")
    private BigDecimal changePercentage;
}
