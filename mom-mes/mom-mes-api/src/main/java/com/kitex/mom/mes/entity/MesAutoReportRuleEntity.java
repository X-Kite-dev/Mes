package com.kitex.mom.mes.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.kitex.common.core.entity.BaseEntity;
import com.kitex.common.core.util.TenantTable;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 设备事件到MES报工事务的可执行映射规则。
 */
@Data
@TenantTable
@Accessors(chain = true)
@TableName("mes_auto_report_rule")
@EqualsAndHashCode(callSuper = true)
@Schema(description = "设备自动报工规则")
public class MesAutoReportRuleEntity extends BaseEntity<MesAutoReportRuleEntity> {
    /** 当前租户内唯一的规则编码，创建后固定。 */
    private String ruleCode;

    /** 实施人员维护的规则名称。 */
    private String ruleName;

    /** 与派工计划设备匹配的本厂设备编码。 */
    private String deviceCode;

    /** 采集端发送的原始事件标识。 */
    private String eventIdentifier;

    /** DELTA 为本次增量，CUMULATIVE 为累计差值，PULSE 为单脉冲。 */
    private String quantityMode;

    /** 读取增量或单脉冲数量乘此倍率换算为工序报工单位。 */
    private BigDecimal quantityMultiplier;

    /** 每次脉冲的原始数量，仅脉冲方式使用。 */
    private BigDecimal pulseQuantity;

    /** 每笔换算后允许的最大报工量，空值表示未另设上限。 */
    private BigDecimal maxSingleQuantity;

    /** 历史计数回退开关，现行累计规则必须经基线交接。 */
    private Boolean counterResetAllowed;

    /** 允许的采集事件延迟，单位为分钟。 */
    private Integer maxEventDelayMinutes;

    /** 限定的主工序编码，空值表示全部适用工序。 */
    private String routeCode;

    /** 限定的实际开工工位编码，空值时仍须满足派工的自动报工条件。 */
    private String worksiteCode;

    /** 规则是否参与新设备事件的匹配。 */
    private Boolean enabled;

    /** 累计模式最后确认的设备读数。 */
    private BigDecimal lastCounterValue;

    /** 最近一次已处理计数边界对应的采集发生时间。 */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime lastEventTime;

    /** 最近一次更新规则运行状态的来源事件号。 */
    private String lastSourceEventId;

    /** 当前批准计数基线归属的派工单。 */
    private String counterArrangeCode;

    /** 当前累计基线的批准交接单主键。 */
    private Long counterBaselineCaseId;

    /** 最后推进累计读数的真实事件主键。 */
    private Long lastCounterEventId;

    /** 当前规则所属的实际工厂。 */
    @TableField(fill = FieldFill.INSERT)
    private String factoryCode;
}
