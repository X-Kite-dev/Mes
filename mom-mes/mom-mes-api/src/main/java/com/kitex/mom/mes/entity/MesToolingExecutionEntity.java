package com.kitex.mom.mes.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import com.kitex.common.core.entity.BaseEntity;
import com.kitex.common.core.util.TenantTable;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * APS锁定工装在实际派工中的领用、使用及寿命结算事实。
 */
@Data
@TenantTable
@TableName("mes_tooling_execution")
@EqualsAndHashCode(callSuper = true)
public class MesToolingExecutionEntity extends BaseEntity<MesToolingExecutionEntity> {

    /**
     * 关联派工编码。
     */
    private String arrangeCode;

    /**
     * 关联工序任务编码。
     */
    private String produceTaskCode;

    /**
     * 关联生产工单编码。
     */
    private String taskCode;

    /**
     * 本次实际领用工装编码。
     */
    private String toolingCode;

    /**
     * 领用时的工装名称。
     */
    private String toolingName;

    /**
     * 工装分类。
     */
    private String toolingType;

    /**
     * 执行状态：CHECKED_IN、IN_USE、RELEASED。
     */
    private String status;

    /**
     * 本派工冻结的寿命份额。零份额仍须领还实物，以十进制文本交付终端。
     */
    @JsonSerialize(using = ToStringSerializer.class)
    private BigDecimal plannedLifeUsage;

    /**
     * 完工实扣量。空表示尚未结算，零表示本派工已归还且无需扣账。
     */
    @JsonSerialize(using = ToStringSerializer.class)
    private BigDecimal actualLifeUsage;

    /**
     * 实际领用人员账号，不是派工可执行人员CSV集合。
     */
    private String checkInWorkerCode;

    /**
     * 实际领用人员姓名。
     */
    private String checkInWorkerName;

    /**
     * 本次领用确认时间。
     */
    private LocalDateTime checkInTime;

    /**
     * 实际开始使用时间。
     */
    private LocalDateTime startTime;

    /**
     * 释放或结算时间。
     */
    private LocalDateTime releaseTime;

    /**
     * MDM 扣减原号。拆派固定实物可引用其他班次已承担的同一笔扣减。
     */
    private String lifeConsumptionRequestId;

    /** 工序固定扣减的实际承担派工编码。变动用量或旧版未核回时为空。 */
    private String fixedChargeArrangeCode;

	/** 本派工的实际完工轮次。升级前协议为空，数据库首轮归为 0。 */
	@TableField(select = false, updateStrategy = FieldStrategy.NEVER)
	private Integer completionVersion;

	/** 本轮固定工装复用的原实际扣减流水主键，变量计量或原协议为空。 */
	@TableField(select = false, updateStrategy = FieldStrategy.NEVER)
	@JsonSerialize(using = ToStringSerializer.class)
	private Long reusedFixedLedgerId;

	/** 实际固定次数正扣减的 MDM 原号，保留原工序级或原派工级凭证。 */
	@TableField(select = false, updateStrategy = FieldStrategy.NEVER)
	private String reusedFixedRequestId;

	/** 原固定扣减的实际承担派工，可能与本轮派工不同。 */
	@TableField(select = false, updateStrategy = FieldStrategy.NEVER)
	private String reusedFixedArrangeCode;

    /** 当前实名作业员可在这张已完工派工发起历史固定用量核账，仅供页面显示。 */
    @TableField(exist = false)
    private Boolean fixedReconciliationAvailable;

    /**
     * 实际所属工厂，持久化时由服务端组织上下文限定。
     */
    @TableField(fill = FieldFill.INSERT)
    private String factoryCode;
}
