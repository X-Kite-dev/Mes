package com.kitex.mom.mes.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.kitex.common.core.entity.BaseEntity;
import com.kitex.common.core.util.TenantTable;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * MES成品入库命令永久幂等凭证。
 */
@Data
@Accessors(chain = true)
@TenantTable
@TableName("mes_task_in_wms_receipt")
@EqualsAndHashCode(callSuper = true)
public class MesTaskInWmsReceiptEntity extends BaseEntity<MesTaskInWmsReceiptEntity> {
    /** 租户内唯一的原成品入库申请号。 */
    private String requestId;

    /** MES 接受的原命令 SHA-256 指纹。 */
    private String requestFingerprint;

    /** 实际来源生产工单主键。 */
    private Long mesTaskId;

    /** 接受申请时的生产工单编码。 */
    private String mesTaskCode;

    /** 工单所属 APS 执行批次号，手工工单可空。 */
    private String apsBatchNo;

    /** 本次批次入库实际回写到各来源计划的份额。历史迁移同时保留已核实的原红冲基数。 */
    @Schema(hidden = true)
    @TableField(updateStrategy = FieldStrategy.NEVER)
    private String apsPlanShares;

    /** 原申请收货仓库编码。 */
    private String warehouseCode;

    /** 原申请数量，单位同分配报工。 */
    private BigDecimal inStockQuantity;

    /** MES 正向入库申请处理时间。 */
    private LocalDateTime handledTime;

    /**
     * ACTIVE/PARTIALLY_REVERSED/REVERSED；历史空值按ACTIVE处理。
     */
    private String reversalStatus;
    /**
     * 最近一次已接收红冲事件号；每个永久事件仍以Inbox独立防重。
     */
    private String reverseEventId;
    /**
     * 累计已红冲数量。
     */
    private BigDecimal reversedQuantity;
    /**
     * 最近一次红冲被MES接收的时间。
     */
    private LocalDateTime reversedTime;

    /** WMS 已作废的未收货原通知主键。有值表示整笔报工分配已释放。 */
    @Schema(description = "未收货作废的仓库通知主键")
    private Long voidNoticeId;

    /** 此次释放时冻结的各来源计划负向命令 JSON，空数组表示手工单无来源计划。 */
    @Schema(hidden = true)
    @TableField(select = false)
    private String voidPlanPayload;

    /** 全部冻结来源计划的回写已确认时间。 */
    @Schema(description = "本次释放的来源计划确认时间")
    private LocalDateTime voidPlanConfirmedAt;

    /** 按原申请区分占用释放与仓库实物红冲，保留旧回执状态。 */
    public String inboundDisposition() {
        if (voidNoticeId != null) {
            return voidPlanConfirmedAt == null ? "VOID_PLAN_PENDING" : "VOID_CONFIRMED";
        }
        return reversalStatus == null ? "LEGACY_UNSPECIFIED" : reversalStatus;
    }

    /** 原入库申请的实际工厂编码。 */
    @TableField(fill = FieldFill.INSERT)
    private String factoryCode;
}
