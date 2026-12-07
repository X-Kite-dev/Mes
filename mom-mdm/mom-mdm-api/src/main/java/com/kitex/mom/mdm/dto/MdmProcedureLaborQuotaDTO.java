package com.kitex.mom.mdm.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

/** 工序人工定额口径，随工程节点冻结，时间原值从同一节点标准取用。 */
@Schema(description = "工序人工定额口径")
@JsonInclude(JsonInclude.Include.ALWAYS)
public record MdmProcedureLaborQuotaDTO(
		/** 每次准备的标准人数，为空表示未设置准备定额。 */
		@Schema(description = "准备标准人数，未配置为空") Integer setupPeople,
		/** 按派工一次或按实际闭合准备段计次，与准备人数同时配置。 */
		@Schema(description = "准备计次：ONCE_PER_DISPATCH 或 PER_RECORDED_SETUP") String setupRule,
		/** 完成一个计量基准的人工加工标准人数。 */
		@Schema(description = "加工标准人数") Integer runPeople,
		/** 按单位、按基本批量比例或按基本批量向上取整。 */
		@Schema(description = "加工折算：PER_UNIT、PER_BASE_BATCH_PRORATED 或 PER_BASE_BATCH_ROUND_UP") String runBasis) {
}
