package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.math.BigDecimal;
import java.util.Date;

@Data
@Schema(description = "当前派工的已投未耗量与来源库位")
public class MesWarehouseFeedLeftDTO {

    @Schema(description = "生产工单编码")
    private String taskCode;

    @Schema(description = "派工单编码")
    private String arrangeCode;

    @Schema(description = "工序任务编码")
    private String produceTaskCode;

    private String productCode;

    private String productName;

    private String batchNo;

    private String routeCode;

    private String routeName;

    private String matCode;

    private String reservationNo;

    private String requirementMatCode;

    private Boolean substituteFlag;

    private BigDecimal substituteRatio;

	/** 同派工、需求物料、实际物料及原比例这一组的工位未耗当量。 */
	@Schema(description = "分组工位未耗对应的需求当量")
	private MesFeedDemandBalanceDTO demandBalance;

    private String matName;

    private String matSpec;

    private String matUnit;

    private String status;

    /** 本组按原单位计量的未耗量，历史数量不完整或自相矛盾时为空。 */
    @Schema(description = "分组未耗量，数量或单位待核时为空")
    private BigDecimal leftNum;

    /** 工站和管理端显示十进制原值，避免浮点取整。 */
    @Schema(description = "分组未耗量的精确十进制文本")
    public String getLeftNumText() {
        return leftNum == null ? null : leftNum.stripTrailingZeros().toPlainString();
    }

    private String judgeStatus;

    private Date lastUsedTime;

    private Boolean isLock;

    private String reason;

    private BigDecimal backNum;

    @Schema(description = "线边库位编码")
    private String siteCode;

    @Schema(description = "线边库位名称")
    private String siteName;

    @Schema(description = "线边仓库编码")
    private String warehouseCode;

    @Schema(description = "线边仓库名称")
    private String warehouseName;

    @Schema(description = "数据所属工厂编码；仅由服务端填充")
    private String factoryCode;

}
