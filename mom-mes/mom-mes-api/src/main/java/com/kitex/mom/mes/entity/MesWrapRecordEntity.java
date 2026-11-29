package com.kitex.mom.mes.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.kitex.common.core.entity.BaseEntity;
import com.kitex.common.core.util.TenantTable;
import com.kitex.mom.mes.dto.MesPackagingDTO;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.experimental.Accessors;

import java.math.BigDecimal;

/**
 * <p>
 * 包装装箱扫码记录 实体类
 * </p>
 *
 * @author kitex
 * @since 2025-04-01
 */
@EqualsAndHashCode(callSuper = true)
@Data
@TenantTable
@Accessors(chain = true)
@Schema(description = "包装装箱扫码记录")
@TableName("mes_wrap_record")
public class MesWrapRecordEntity extends BaseEntity<MesWrapRecordEntity> {

    @Schema(description = "关联报工记录ID")
    private Long reportId;

    @Schema(description = "已封装箱码；为空表示当前尚未封箱")
    private String wrapCode;

    /**
     * 工单编码
     */
    @Schema(description = "工单编码")
    private String taskCode;

    /**
     * 工序任务编号
     */
    @Schema(description = "工序任务编号")
    private String procedureTaskCode;

    /**
     * 派工单号
     */
    @Schema(description = "派工单号")
    private String arrangeCode;

    /**
     * 报工条码
     */
    @Schema(description = "报工条码")
    private String transferCode;

    /** 原报工的包装模式，供重组候选及提交时核对是否允许拆量。 */
    @TableField(exist = false)
    @Schema(description = "原报工模式，PACKAGE_QUANTITY 可拆量，逐件只能整件移动")
    private String sourceReportMode;

    /** 原报工的实物或质量数量不允许装入目标箱时的原因，按当前状态读取。 */
    @TableField(exist = false)
    @Schema(description = "本行的重组质量限制，空值表示未发现该限制", accessMode = Schema.AccessMode.READ_ONLY)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    private String repackHoldReason;

    /** 查询箱单时按当前组织和实物来源回读的整笔报工余额。 */
    @TableField(exist = false)
    @Schema(description = "原报工及其质量余额，仅供箱单核对", accessMode = Schema.AccessMode.READ_ONLY)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    private MesPackagingDTO.BoxReport source;

    @Schema(description = "本包装内容数量")
    private BigDecimal quantity;

    @Schema(description = "拆箱后尚可用于重组的数量")
    private BigDecimal availableQuantity;

    @Schema(description = "内容状态 STAGED/PACKED/UNPACKED/PARTIAL/MOVED/REVERSED")
    private String packingStatus;

    @Schema(description = "重组内容的来源记录ID")
    private Long sourceRecordId;

    @Schema(description = "最近包装操作请求号")
    private String operationRequestId;

    /**
     * 所属组织
     */
    @Schema(description = "工厂编码 - 数据所属的工厂编码")
    @TableField(fill = FieldFill.INSERT)
    private String factoryCode;

}
