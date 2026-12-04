package com.kitex.mom.mes.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.kitex.mom.mdm.dto.MdmProcedureLaborQuotaDTO;
import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 实际生产时间统计合同。秒数用文本传输，防止前端将未知量或大数误转为零。
 */
public final class MesProductionTimeDTO {

    private MesProductionTimeDTO() {
    }

    /** 单张原派工的冻结标准和所选区间内的实际工时，均由当前工厂的正式来源提供。 */
    public record StandardComparison(
            /** 实际授权工厂编码。 */ String factoryCode,
            /** 原派工和本次实际统计范围。 */ Query scope,
            /** 原派工主键，文本保留完整精度。 */ String arrangeId,
            /** 派工原稳定路线节点，历史可能缺失。 */ String routeNodeCode,
            /** 派工原主工序编码。 */ String processCode,
            /** 本次同一读快照的实际观察时刻。 */ LocalDateTime observedAt,
            /** 原工程标准，节点或来源不可核时为空。 */ FrozenStandard original,
            /** 只展示该派工原接收采用证明对应的标准；未证明时为空。 */ FrozenStandard adopted,
            /** 接收采用原账凭证；无记录时为空。 */ MesEngineeringLaborStandardDTO.Adoption adoption,
            /** 节点或接收来源待核说明，已核时为空。 */ String standardGap,
            /** 实际工时按所选时窗裁剪，以秒或人秒回传。 */ Metrics actual,
            /** 实际区间来源行数，含因证据有缺口而未计入的行。 */ long actualSourceCount,
            /** 本次实际范围的取数与归属缺口。 */ List<String> actualGaps,
            /** 同派工的准备历时核对和完工产出对账。 */ DispatchReconciliation dispatchReconciliation) {
    }

    /** 同一次工时快照内的正式准备、整派工产出、报工速度及人工定额。 */
    public record DispatchReconciliation(
            /** 正式准备段的实际历时及参考。 */ SetupReconciliation setup,
            /** 整派工的有效产出及加工人时。 */ OutputReconciliation output,
            /** 从同一采用账复算的人工定额对照。 */ LaborQuotaReconciliation laborQuota,
            /** 整张已完工派工的净运行和有效报工速度。 */ ThroughputReconciliation throughput) {
    }

    /** 按完整原派工生命周期核算的报工产出密度。 */
    public record ThroughputReconciliation(
            /** 原 RUN 段合计秒数，完整性待核时为空。 */ String processingSeconds,
            /** 同一有效报工量除以净加工小时数，计量单位沿原报工。 */ String unitsPerHour,
            /** 净加工秒数除以有效报工量，零产出时为空。 */ String secondsPerUnit,
            /** 完整 RUN 段数量，时间待核时为空。 */ Integer runCount,
            /** 原报工计量单位，产出待核时为空。 */ String unit,
            /** 报工、时间或单位不能计算的岗位提示；已核且非零时为空。 */ String gap) {
    }

    /** 准备与加工按各自的实际批准人时核对，缺项保持待核。 */
    public record LaborQuotaReconciliation(
            /** 该派工采用的冻结定额规则，未配置或无采用证明时为空。 */ MdmProcedureLaborQuotaDTO policy,
            /** 准备实际、标准和差额，未配置准备人数时为空。 */ LaborQuotaLine preparation,
            /** 以已放行单位折算出的加工定额。 */ LaborQuotaLine processing,
            /** 定额整体待核原因，可分项计算时为空。 */ String gap) {
    }

    /** 单类人工定额差，按人秒返回。 */
    public record LaborQuotaLine(
            /** 同窗有效批准人秒，缺证为空。 */ String actualPersonSeconds,
            /** 依据原采用标准及实际基准计算的定额人秒，缺证为空。 */ String standardPersonSeconds,
            /** 实际人秒减定额人秒；负数表示少用。 */ String differencePersonSeconds,
            /** 标准准备计数或用于加工折算的已放行量。 */ String basisQuantity,
            /** 本次基准单位，准备为次，加工为原报工单位。 */ String basisUnit,
            /** 当行不能复算的实际原因。 */ String gap) {
    }

    /** 按本次查询完整覆盖的正式准备段核参考历时；秒数精确传输，缺证为空。 */
    public record SetupReconciliation(
            /** 全部可核闭合的准备段数量。 */ Integer completedCount,
            /** 相同准备段的实际历时总秒数。 */ String actualSeconds,
            /** 接收采用的单次准备标准乘以这些准备段数量。 */ String referenceSeconds,
            /** 实际历时减参考历时，负数表示少用时间，单位秒。 */ String differenceSeconds,
            /** 准备段或原标准不能核清的原因。 */ String gap,
            /** 同窗原准备段身份和起止时间，最多返回前200条。 */ List<SetupSegment> segments) {
    }

    /** 当前派工的正式准备来源摘要。 */
    public record SetupSegment(
            /** 原执行段主键文本。 */ String id,
            /** 现场确认准备开始时间。 */ LocalDateTime startTime,
            /** 现场确认准备结束或取消时间，尚未结束时为空。 */ LocalDateTime endTime,
            /** 原号核实取消，保留实际区间供核对。 */ boolean verifiedCancellation) {
    }

    /** 整张完工派工的有效报工量、质量余额及批准加工人时。 */
    public record OutputReconciliation(
            /** VERIFIED 表示产出已核，PENDING 表示产出或统计范围待核。 */ String state,
            /** 扣纠正和原冲销后的有效报工量。 */ String quantity,
            /** 当前已放行量，含免检及批准放行，质量依据待核时为空。 */ String releasedQuantity,
            /** 当前待判量，质量依据待核时为空。 */ String pendingQuantity,
            /** 当前判退量，质量依据待核时为空。 */ String rejectedQuantity,
            /** 原生产报工的计量单位编码。 */ String unit,
            /** 实际原报工物料编码。 */ String material,
            /** 同范围已批准的加工人秒，未核时为空。 */ String approvedLaborSeconds,
            /** 质量量全部判定后，已批准加工人秒除以已放行量。 */ String secondsPerUnit,
            /** 本次核对的正常产出原报工笔数，含后来冲销的原笔。 */ Integer reportCount,
            /** 产出或加工人时存在缺证时提示原因。 */ String gap) {
    }

    /** 按发布证据保留原批量、标准原值与单位。 */
    public record FrozenStandard(
            /** 正式工程发布主键，使用精确文本。 */ String releaseId,
            /** 对应原标准原文的 SHA-256。 */ String sourceFingerprint,
            /** 原活动基本批量与单位。 */ MesEngineeringLaborStandardDTO.Basis basis,
            /** 准备、人工加工、机器加工和拆卸的原标准。 */ List<MesEngineeringLaborStandardDTO.Measure> measures,
            /** 已证明随该版本采用的人工定额口径，未配置为空。 */ MdmProcedureLaborQuotaDTO laborQuota) {
    }

    @Data
    @Accessors(chain = true)
    public static class Query {
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
        private LocalDateTime startTime;
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
        private LocalDateTime endTime;
        private String taskCode;
        private String produceTaskCode;
        private String arrangeCode;
        /** 原派工主键，和工单、工序任务、派工编码一起限定明细。 */
        private String arrangeId;
        private String workshopCode;
        private String shiftCode;
        /** 与taskCode组合限定生产标识；成对指定，不改变现场采集类型。 */
        private String identifier;
        private String identifierType;
        private String groupBy = "TASK";
        private Integer detailPage = 1;
        private Integer detailSize = 50;

        @JsonAnySetter
        public void rejectUnknown(String field, Object value) {
            throw new IllegalArgumentException("生产时间统计不支持条件：" + field);
        }
    }

    @Data
    @Accessors(chain = true)
    public static class Fact {
        private String sourceType;
        private String sourceId;
        private String taskCode;
        private String produceTaskCode;
        private String arrangeCode;
        /** 采集来源实际关联的派工主键，文本传输保留 bigint 精度。 */
        private String arrangeId;
        private String workshopCode;
        private String shiftCode;
        private String deviceCode;
        private String workerCode;
        /** 有效人工申报中的原员工主键。 */
        private String workerId;
        /** 人员工时查询投影的原申报姓名；其他来源为空。 */
        private String workerName;
        /** 人员工时查询投影的原派工作业段主键文本；其他来源为空。 */
        private String laborSegmentId;
        private String identifier;
        private String identifierType;
        /**
         * RUN 为派工加工，LABOR 为加工人时，SETUP_LABOR 为准备人时，PAUSE 为派工暂停，
         * WORKPIECE_RUN 和 WORKPIECE_PAUSE 分别为工件加工和暂停。
         */
        private String kind;
        private LocalDateTime startTime;
        private LocalDateTime endTime;
        private String state;
        private Boolean eligible;
        private String reason;
    }

    @Data
    @Accessors(chain = true)
    public static class Metrics {
        private String processingSeconds;
        private String openProcessingSeconds;
        private String pausedSeconds;
        /** 原工时口径的有效加工人时，单位秒。 */
        private String laborSeconds;
        /** 经现场准备段和有效申报核验的人时，单位秒；无依据时为空。 */
        private String preparationLaborSeconds;
        private String workpieceProcessingSeconds;
        private String openWorkpieceProcessingSeconds;
        private String workpiecePausedSeconds;
        private long openIntervalCount;
        private long invalidSourceCount;
        private long unclassifiedPauseCount;
    }

    @Data
    @Accessors(chain = true)
    public static class Group {
        private String key;
        private String label;
        private String taskCode;
        private String produceTaskCode;
        private String arrangeCode;
        /** 按派工分组时返回原派工主键，用于精确下钻。 */
        private String arrangeId;
        private String identifier;
        private String identifierType;
        private Metrics metrics;
    }

    @Data
    @Accessors(chain = true)
    public static class Detail {
        private Fact fact;
        private LocalDateTime windowStart;
        private LocalDateTime windowEnd;
        private String seconds;
        private boolean included;
        private boolean ongoing;
        private String issue;
    }

    @Data
    @Accessors(chain = true)
    public static class Result {
        private String contract = "MES_PRODUCTION_TIME_V1";
        private String factoryCode;
        private Query scope;
        private LocalDateTime observedAt;
        private Metrics totals = new Metrics();
        private List<Group> groups = new ArrayList<>();
        private List<Detail> details = new ArrayList<>();
        private long detailTotal;
        private List<String> dataGaps = new ArrayList<>();
        private List<String> metricDefinitions = new ArrayList<>();
    }
}
