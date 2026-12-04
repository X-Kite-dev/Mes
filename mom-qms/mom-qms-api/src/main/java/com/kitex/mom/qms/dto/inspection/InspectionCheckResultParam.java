package com.kitex.mom.qms.dto.inspection;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.experimental.Accessors;

/**
 * 提交质检结果
 *
 * @author kitex
 * @date 2022/12/5
 */
@Data
@Accessors(chain = true)
@Schema(description = "提交质检结果参数")
public class InspectionCheckResultParam {

    @Schema(description = "质检任务项ID")
    private Long detailId;

    @Schema(description = "检测结果")
    private InspectionItemResultRecord record;

	/**
	 * 填报本个样本前所观察的已实测样本数。正式委外实收必填，用于拒绝重试或并行产生的过时输入。
	 * 同批同项有多笔测量时，期望数沿该项顺序递增。
	 */
	@Schema(description = "填报本样本前的该检验项已实测数量，正式委外实收必填")
	private Integer expectedFinishNum;

}
