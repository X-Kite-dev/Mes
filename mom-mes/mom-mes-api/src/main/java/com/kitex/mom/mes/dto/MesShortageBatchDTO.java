package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.experimental.Accessors;

import java.util.List;

/** 缺料重排所选的一张正式执行批。计划和车间分别按原账核实全部来源份额。 */
@Data
@Accessors(chain = true)
@Schema(description = "缺料重排原执行批次")
public class MesShortageBatchDTO {
    /** 原正式排产任务主键。 */
    @Schema(description = "正式 APS 任务主键")
    private Long taskId;

    /** 原执行批次主键，和接单永久号共同确定物理工单。 */
    @Schema(description = "执行批次主键")
    private Long batchId;

    /** 原执行批号。 */
    @Schema(description = "执行批号")
    private String batchNo;

    /** SINGLE 单批、SPLIT 拆批或 MERGED 合批。 */
    @Schema(description = "原批次类型")
    private String batchType;

    /** 实际生产工单的主来源计划号。 */
    @Schema(description = "批次主计划号")
    private String primaryIssueNo;

    /** APS 发布与 MES 接单共同保存的来源分配指纹。 */
    @Schema(description = "原批次来源指纹")
    private String sourceFingerprint;

    /** 产品基本单位的整批数量，以十进制文本传输。 */
    @Schema(description = "整批数量")
    private String quantity;

    /** 所有来源计划及数量，按原分配顺序排列。 */
    @Schema(description = "完整来源分配")
    private List<Share> sources;

    /** 同一批内一张来源计划的原始分量。 */
    @Data
    @Accessors(chain = true)
    public static class Share {
        /** 原来源计划的主键。 */
        @Schema(description = "来源计划主键")
        private Long issueId;

        /** 原来源计划的业务单号。 */
        @Schema(description = "来源计划号")
        private String issueNo;

        /** 本来源分到此批的数量，单位与整批一致。 */
        @Schema(description = "来源分量")
        private String quantity;
    }
}
