package com.kitex.mom.mes.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.kitex.common.core.entity.BaseEntity;
import com.kitex.common.core.util.TenantTable;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;

/**
 * 派工任务每次连续加工及现场准备区间。暂停与复工切段，保留可核验的实际时间来源。
 */
@Data
@TenantTable
@Accessors(chain = true)
@TableName("mes_task_execution_segment")
@EqualsAndHashCode(callSuper = true)
@Schema(description = "派工任务连续生产时间段")
public class MesTaskExecutionSegmentEntity extends BaseEntity<MesTaskExecutionSegmentEntity> {
    private Long arrangeId;
    private String arrangeCode;
    private Integer segmentNo;
    /** RUN 为加工，SETUP 为具备实名起止证据的现场准备，DISASSEMBLY 为预留分类。 */
    @Schema(description = "RUN 加工，SETUP 现场准备，DISASSEMBLY 预留")
    private String segmentType;
    private LocalDateTime startTime;
    private LocalDateTime endTime;
    private Long durationSeconds;
    @Schema(description = "OPEN/CLOSED/CANCELLED")
    private String status;
    /** 段结束事件。准备完成或明确取消分别保存 SETUP_FINISH、SETUP_CANCEL。 */
    @Schema(description = "PAUSE/FINISH/CLOSE/LEGACY_GAP/SETUP_FINISH/SETUP_CANCEL")
    private String closeReason;
    private Boolean sampleEligible;
    private String exclusionReason;
    private String taskCode;
    private String produceTaskCode;
    private String processCode;
    private String materialCode;
    private String stationCode;
    private String deviceCode;
    private String workerCodes;
    @TableField(fill = FieldFill.INSERT)
    private String factoryCode;
}
