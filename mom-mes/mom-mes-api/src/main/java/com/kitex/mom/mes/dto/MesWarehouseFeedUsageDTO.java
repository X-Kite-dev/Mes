package com.kitex.mom.mes.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 移动端投料记录与实耗读数。业务单号、主键及数量均保留原值。 */
@Data
@Schema(description = "原投料使用情况")
public class MesWarehouseFeedUsageDTO {

	/** 投料原行主键文本。 */
	@Schema(description = "投料原行主键文本")
	private String id;

	/** 生产工单号。 */
	@Schema(description = "生产工单号")
	private String taskCode;

	/** 派工单号。 */
	@Schema(description = "派工单号")
	private String arrangeCode;

	/** 工序任务号。 */
	@Schema(description = "工序任务号")
	private String produceTaskCode;

	/** 实际投入物料编码。 */
	@Schema(description = "实际投入物料编码")
	private String matCode;

	/** 原投料记录的 WMS 预留单号，可空。 */
	@Schema(description = "原投料 WMS 预留单号")
	private String reservationNo;

	/** 原投料绑定的需求物料编码。 */
	@Schema(description = "原需求物料编码")
	private String requirementMatCode;

	/** 原投料登记的替代标志，历史记录可空。 */
	@Schema(description = "原投料替代标志")
	private Boolean substituteFlag;

	/** 每一需求单位对应的实际投料数量，保留原比例精度。 */
	@Schema(description = "原替代比例，精确十进制文本")
	@JsonSerialize(using = ToStringSerializer.class)
	private BigDecimal substituteRatio;

	/** 本行原需求单位、折合实耗、已撤及未耗，普通主料行为空。 */
	@Schema(description = "替代投料需求当量")
	private MesFeedDemandBalanceDTO demandBalance;

	/** 实际投入物料名称。 */
	@Schema(description = "实际投入物料名称")
	private String matName;

	/** 投料时规格。 */
	@Schema(description = "投料时规格")
	private String matSpec;

	/** 投料批次。 */
	@Schema(description = "投料批次")
	private String matBatch;

	/** 投料基本单位。 */
	@Schema(description = "投料基本单位")
	private String matUnit;

	/** 按原单位记录的投入量文本。 */
	@Schema(description = "按原单位记录的投入量文本")
	private String feedNum;

	/** 按原单位记录的净实耗量文本，历史缺失时为空。 */
	@Schema(description = "按原单位记录的净实耗量文本，历史缺失时为空")
	private String usedNum;

	/** 已入账并回到原库位的原单位数量。 */
	@Schema(description = "累计撤料数量文本")
	private String withdrawnNum;

	/** 按原单位计算的未耗量文本，数量或单位不明时为空。 */
	@Schema(description = "按原单位计算的未耗量文本，数量或单位不明时为空")
	private String remaining;

	/** 使用状态，UNUSED 未使用、PARTIAL 部分使用、USED 已耗尽、HAS_WITHDRAWAL 有部分撤料、WITHDRAWN 全部已撤、UNKNOWN 数量待核。 */
	@Schema(description = "使用状态，UNUSED 未使用、PARTIAL 部分使用、USED 已耗尽、HAS_WITHDRAWAL 有部分撤料、WITHDRAWN 全部已撤、UNKNOWN 数量待核")
	private String usageState;

	/** 原投料供应商名称。 */
	@Schema(description = "原投料供应商名称")
	private String supplierName;

	/** 投料库位名称。 */
	@Schema(description = "投料库位名称")
	private String siteName;

	/** 投料人员编码。 */
	@Schema(description = "投料人员编码")
	private String feedPersonCode;

	/** 投料人员姓名。 */
	@Schema(description = "投料人员姓名")
	private String feedPersonName;

	/** 原投料行检验结果。 */
	@Schema(description = "原投料行检验结果")
	private String inspectionResult;

	/** 实际投料时间。 */
	@Schema(description = "实际投料时间")
	private LocalDateTime feedTime;
}
