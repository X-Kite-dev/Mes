package com.kitex.mom.plan.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 智能 APS 正式排程异步下达 MES 的不可变载荷和逐项回执。
 */
public final class PlnApsMesDispatchDTO {

    private PlnApsMesDispatchDTO() {
    }

    @Data
    @Accessors(chain = true)
    @Schema(description = "PLAN冻结的MES初始排程下达信封")
    public static class Envelope {
        private String contractVersion;
        private String requestId;
        private String caseId;
        private String scenarioId;
        private String selectedTaskId;
        private String publicationFingerprint;
        private String factoryCode;
        private String mrpAuthority;
        private String planningPolicyId;
        private Integer planningPolicyVersion;
        private String planningPolicyFingerprint;
        private String productionOrderSyncMode;
        private String formalPlanContractNo;
        private Integer formalPlanContractVersion;
        private String formalPlanContractFingerprint;
        private List<PlanItem> items;
    }

    @Data
    @Accessors(chain = true)
    @Schema(description = "MES初始排程的单个PLAN计划项")
    public static class PlanItem {
        private String dispatchKey;
        private String issueId;
        private String issueNo;
        private List<String> issueIds;
        private List<String> issueNos;
        private String productCode;
        private String productName;
        private String workshopCode;
        private String workshopName;
        private String dispatchEvidenceFingerprint;
        private String operationEvidenceFingerprint;
        private Integer operationCount;

        /** 该下达单元实际锁定的来源计划数量；旧载荷没有此项。 */
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private List<PlannedSource> plannedSources;
    }

    /**
     * 正式发布时锁定的一笔来源计划及数量。
     *
     * @param issueId 当前实际工厂的原来源计划主键文本
     * @param issueNo 原来源计划业务编号
     * @param productCode 原计划产品编码
     * @param quantity 原锁定产品数量，十进制文本；单位由实际产品接单及仓库凭证核对
     */
    public record PlannedSource(String issueId, String issueNo, String productCode, String quantity) {}

    @Data
    @Accessors(chain = true)
    @Schema(description = "MES初始排程单项回执")
    public static class ItemReceipt {
        /** 冻结时确定的下达单元键，合批单元可包含多条计划。 */
        private String dispatchKey;
        /** 主来源计划的主键。 */
        private String issueId;
        /** 主来源计划号。 */
        private String issueNo;
        /** 本单元涉及的来源计划主键。 */
        private List<String> issueIds;
        /** 本单元涉及的来源计划号。 */
        private List<String> issueNos;
        /** 单元投递结果，SUCCEEDED 已确认，REJECTED 已拒绝，RETRY_WAIT 待重试。 */
        private String status;
        /** 本次投递的接收说明或失败原因。 */
        private String message;
        /** PLAN 记录本次处理结果的时间。 */
        private LocalDateTime processedTime;

        /** 本单元实际确认的 MES 工单。早期回执及未成功的单元没有此字段。 */
        @Schema(description = "按实际接单列出的工单，拆批可返回多张")
        private List<MesOrderReceipt> mesOrders;

        /** 查询时按本单元各工单的原接单量合计。未确认或原件不全时为空。 */
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "本下达单元的接单总量，按产品单位以十进制文本返回")
        private String totalAcceptedQuantity;
    }

    /** 从 MES 原接单回执及其匹配的冻结载荷取得的一张工单。 */
    @Data
    @Accessors(chain = true)
    @Schema(description = "MES 工单接收明细")
    public static class MesOrderReceipt {
        /** 本工单的永久接单请求号，用于重放核对。 */
        @Schema(description = "MES 接单请求号")
        private String requestId;

        /** 原回执的工单主键，以字符串传输以保留精度。 */
        @Schema(description = "MES 工单主键")
        private String taskId;

        /** MES 首次接单生成的生产工单编码。 */
        @Schema(description = "MES 工单编码")
        private String taskCode;

        /** 该工单所属的 APS 执行批号；普通计划为空。 */
        @Schema(description = "APS 执行批号")
        private String apsBatchNo;

        /** 已确认接单载荷的应产量，按工单物料的数量单位传输十进制原值。 */
        @Schema(description = "工单接单数量")
        private String acceptedQuantity;

        /** MES 首次接收这张工单的时间，重放时沿用原值。 */
        @Schema(description = "MES 首次接单时间")
        private LocalDateTime acceptedTime;
    }

    /**
     * 案件、正式发布和下达原单之间的组织归属。历史下达可缺少已核实的 A3 发布号。
     *
     * @param tenantId 下达所属租户主键的精确文本
     * @param factoryCode 下达所属实际工厂
     * @param caseId 原案件主键
     * @param caseNo 原案件业务编号
     * @param outboxId 原 MES 下达单主键
     * @param publishRequestId 已消费审批与正式情景均确认的 A3 发布请求号
     */
    @Schema(description = "正式下达原单来源")
    public record Origin(@Schema(description = "租户主键") String tenantId,
                         @Schema(description = "实际工厂") String factoryCode,
                         @Schema(description = "原案件主键") String caseId,
                         @Schema(description = "原案件编号") String caseNo,
                         @Schema(description = "原下达单号") String outboxId,
                         @Schema(description = "已核实的 A3 发布请求号，历史记录可空") String publishRequestId) {
    }

    /**
     * 计划员按原号查询的只读结果。
     *
     * @param origin 实际组织和原案件、发布、下达标识
     * @param dispatch 指定下达单自身的处理状态、批次和工单回执
     */
    @Schema(description = "按原号核对 MES 下达")
    public record OriginalDispatch(@Schema(description = "原单来源") Origin origin,
                                   @Schema(description = "原下达单回执") DispatchView dispatch) {
    }

    @Data
    @Accessors(chain = true)
    @Schema(description = "APS到MES下达队列视图")
    public static class DispatchView {
        private String outboxId;
        /** 与该下达单匹配的已消费 A3 审批的发布请求号，历史依据缺失时为空。 */
        @Schema(description = "经原审批确认的 A3 发布请求号")
        private String publishRequestId;
        private String caseId;
        private String scenarioId;
        private String selectedTaskId;
        private String requestId;
        private String requestFingerprint;
        private String publicationFingerprint;
        private String status;
        private Integer attemptCount;
        private Integer dispatchedCount;
        private Integer failedCount;
        private LocalDateTime nextRetryTime;
        private String lastError;
        private List<ItemReceipt> receipts;

        /** 与已核正式发布对应的全部原计划数量；原数据不完整时省略。 */
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private List<PlannedSource> plannedSources;
        private LocalDateTime queuedTime;
        private LocalDateTime sentTime;
        private LocalDateTime completedTime;
    }

    @Data
    @Schema(description = "人工重试MES下达命令")
    public static class RetryCommand {
        /** 计划员核对失败原因后填写的处理依据。 */
        @Schema(description = "人工重试依据，最多500字")
        private String reason;
    }

    /** 计划员在执行跟踪中实际查看并确认的一次失败投递。 */
    @Data
    @Schema(description = "按原下达单与失败轮次重新入队")
    public static class ConfirmedRetryCommand {
        /** 原下达单发布时生成的永久 MES 请求号。 */
        @Schema(description = "原MES下达请求号")
        private String requestId;

        /** 打开确认框时的发送次数，防止沿旧观察重试另一轮失败。 */
        @Schema(description = "已核对的发送次数")
        private Integer attemptCount;

        /** 本次人工核对的队列状态，例如 MANUAL_REVIEW。 */
        @Schema(description = "已核对的下达状态")
        private String status;

        /** 本次重新入队的人工依据。 */
        @Schema(description = "人工重试依据，最多500字")
        private String reason;
    }
}
