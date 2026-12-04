package com.kitex.mom.mes.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.math.BigDecimal;
import java.util.Date;

/**
 * 生产工单当前详情投影，含精确组织、来源和冻结依据，用于命令后的原单事实核对。
 * 不是可回写实体或某次普通管理命令的永久回执。
 */
@Data
public class MesTaskDTO {

	/**
	 * 精确父工单身份，按字符串传输以保留Long精度。
	 */
	@JsonFormat(shape = JsonFormat.Shape.STRING)
	private Long id;

	/**
	 * 数据库原单所属租户身份，只读；不得从列表或当前会话补造。
	 */
	@JsonFormat(shape = JsonFormat.Shape.STRING)
	@Schema(description = "原单所属租户ID")
	private Long tenantId;

	/**
	 * 数据库原单所属实际工厂编码，已经读取权限核对。
	 */
	@Schema(description = "原单所属工厂编码")
	private String factoryCode;

	/**
	 * 原单来源类型，例如MANUAL手工、REWORK返工；仅MANUAL候选不等于已取得作废资格。
	 */
	@Schema(description = "原单来源类型")
	private String resourceType;

    @Schema(description = "工单编码")
    private String code;

    @Schema(description = "工单类型 成品计划 零件计划")
    private String type;

    @Schema(description = "生产计划单号")
    private String planNo;

    @Schema(description = "生产订单号")
    private String productionOrder;

    @Schema(description = "物料编码")
    private String matCode;

    @Schema(description = "物料名称")
    private String matName;

    @Schema(description = "规格型号")
    private String matSpec;

    @Schema(description = "计划开始时间")
    private Date planStartDate;

    @Schema(description = "计划结束时间")
    private Date planEndDate;

    @Schema(description = "总需求数量")
    private BigDecimal noticeNum;

	/** 工单冻结的物料计量口径，整件或可分割。历史无记录时为空。 */
	@Schema(description = "工单冻结的物料计量口径")
	private String inboundAllocationMode;

	/** APS 正式下达的批次号。独立手工工单没有来源计划分摊。 */
	@Schema(description = "APS 来源批次号")
	private String apsBatchNo;

    @Schema(description = "日需求数量")
    private BigDecimal dayNeedNum;

    @Schema(description = "已排产数量")
    private BigDecimal plannedNum;

    @Schema(description = "完成数量")
    private BigDecimal completeNum;

    @Schema(description = "成品入库量")
    private BigDecimal inStockNum;

    @Schema(description = "不合格品数量")
    private BigDecimal unPassNum;

    @Schema(description = "已下达数量")
    private BigDecimal alreadyNoticeNum;

    @Schema(description = "开始时间")
    private Date startTime;

    @Schema(description = "完成时间")
    private Date finishTime;

    @Schema(description = "状态 新建、下达、已派工、生产中、完成")
    private String status;

    @Schema(description = "bomId")
    private String bomId;

    @Schema(description = "bom快照")
    private String bomSnapshot;

    @Schema(description = "bom版本")
    private String bomVersion;

    @Schema(description = "工艺路线id")
    private Long processRouteId;

    @Schema(description = "工艺路线快照")
    private String processRouteSnapshot;

    @Schema(description = "工艺路线版本")
    private String processRouteCode;

    @JsonFormat(shape = JsonFormat.Shape.STRING)
    @Schema(description = "精确工程版本ID")
    private Long engineeringReleaseId;

    @Schema(description = "工程版本原文SHA256")
    private String engineeringContentHash;

    @Schema(description = "路线内工程显示版本号")
    private Integer engineeringVersionNo;

    @Schema(description = "MDM工程联合包原始冻结正文，仅供核对本工单执行依据")
    private String engineeringBundleSnapshot;

    @Schema(description = "返工来源生产工单")
    private String sourceTaskCode;

    @Schema(description = "返工来源实际工序任务")
    private String sourceProduceTaskCode;

	/** 正式返工建单的永久请求号，非返工单为空。批返工可沿此号核对 QMS 原批准。 */
	@Schema(description = "原返工请求号")
	private String reworkRequestId;

	/** 原质量检验类型，工序检验或成品检验。非返工单为空。 */
	@Schema(description = "返工来源检验类型")
	private String sourceInspectionType;

	/** 同租户同实际工厂的原检验任务主键，跨端按精确长整数文本传输。 */
	@JsonFormat(shape = JsonFormat.Shape.STRING)
	@Schema(description = "原检验任务主键")
	private Long sourceInspectionTaskId;

	/** 逐件或传统返工的原处置记录主键；由批返工批准凭证建单时为空。 */
	@JsonFormat(shape = JsonFormat.Shape.STRING)
	@Schema(description = "原质量处置主键")
	private Long sourceHandleRecordId;

	/** 已获实际回执的当前返工复检任务主键，未生成或已撤回时为空。 */
	@JsonFormat(shape = JsonFormat.Shape.STRING)
	@Schema(description = "当前返工复检任务主键")
	private Long reinspectionTaskId;

    @Schema(description = "返工执行主工序")
    private String reworkProcessCode;

    @Schema(description = "返工执行稳定节点")
    private String reworkRouteNodeCode;

    @Schema(description = "车间编码")
    private String workshopCode;

    @Schema(description = "车间名称")
    private String workshopName;

    @Schema(description = "包装编码")
    private String wrapCode;

    @Schema(description = "包装容量")
    private String wrapCapacity;

    @Schema(description = "批次号生成规则")
    private String batchRuleCode;

    @Schema(description = "流转卡绑定")
    private String transferCode;

    @Schema(description = "成品待入库量")
    private BigDecimal unInStockNum;
}
