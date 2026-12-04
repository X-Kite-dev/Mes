package com.kitex.mom.mes.dto;

import com.kitex.mom.mes.entity.MesReportReverseOperationEntity;
import com.kitex.mom.mes.entity.MesReportReverseRequestEntity;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 报工受控冲销命令、事实证据与履历。
 */
public final class MesReportReverseRequestDTO {
    private MesReportReverseRequestDTO() {
    }

    @Data
    @Accessors(chain = true)
    public static class SubmitCommand {
        private Long reportId;
        @Schema(description = "SINGLE或IDENTIFIER_CHAIN；为空时采用预览推荐范围")
        private String correctionMode;
        @Schema(maxLength = 64)
        private String requestId;
        @Schema(maxLength = 64)
        private String expectedEvidenceFingerprint;
        @Schema(maxLength = 500)
        private String reason;
        @Schema(description = "部分数量纠正时的冲减数量；完整冲销不填")
        private BigDecimal correctionQuantity;
        @Schema(description = "批准后是否生成可分次使用的受控重报许可")
        private Boolean createReReportPermit;
    }

    @Data
    @Accessors(chain = true)
    public static class ReviewCommand {
        private Long requestId;
        @Schema(maxLength = 64)
        private String operationRequestId;
        @Schema(maxLength = 64)
        private String expectedEvidenceFingerprint;
        private Boolean approved;
        @Schema(maxLength = 500)
        private String reason;
        /** 复核人实际退回的原件规范码，逐件返工批准时须复扫或录入。 */
        @Schema(description = "逐件返工原件规范码", maxLength = 200)
        private String observedIdentifier;
    }

    @Data
    @Accessors(chain = true)
    public static class WithdrawCommand {
        private Long requestId;
        @Schema(maxLength = 64)
        private String operationRequestId;
        @Schema(maxLength = 500)
        private String reason;
    }

    @Data
    @Accessors(chain = true)
    public static class Evidence {
        private MesTaskReportEntity report;
        /** 当前报工所属的原工单主键，供仓库按权查看原通知、入库单及过账流水。 */
        @Schema(description = "原工单主键，十进制文本")
        private String taskId;
        /** 原报工的派工主键，与报工号共同用于核对质检来源。 */
        @Schema(description = "原派工主键，十进制文本")
        private String arrangeId;
        @Schema(description = "服务端推荐且本次指纹对应的冲销范围")
        private String correctionMode;
        @Schema(description = "按实际撤回顺序排列的冻结报工")
        private List<ChainReport> chainReports;
        private String evidenceFingerprint;
        private Boolean eligible;
        private List<String> blockers;
        private MesReportReverseRequestEntity activeRequest;
        private BigDecimal effectiveQuantity;
        /** 末道工序采用整件口径时，部分纠正后须余下正整数件。 */
        @Schema(description = "当前末道报工的有效余量须为整件")
        private Boolean wholeFinalOutput;
        /** 各检验阶段共同可核减的整件数，含上界；另须小于有效报工量。免检时为空。 */
        @Schema(description = "当前各阶段已签收退件支持的最大件数")
        private Integer inspectedReturnLimit;
        /** 同一份原报工在箱单和纠正页面的质量分量，使用报工单位和十进制文本。 */
        @Schema(description = "原报工的有效、放行、待判和判退数量")
        private MesPackagingDTO.BoxReport outputBalance;
        /** 当前包装内容行的状态数量。无包装业务时为空，缺证时返回待核原因。 */
        @Schema(description = "原报工当前封箱、待封及已拆出数量")
        private PackingBalance packingBalance;
        /** 原报工单位的可申请数量上界（不含），当前有业务阻断时为零。 */
        @Schema(description = "部分纠正数量的开区间上界，零表示当前不可申请")
        private BigDecimal maxPartialCorrectionQuantity;
        private Boolean partialCorrectionSupported;
        private String partialCorrectionMessage;
        /** 逐件返工的返工产出、原退回库存及来源计划，普通报工为空。 */
        @Schema(description = "逐件返工退回依据")
        private PieceRework pieceRework;
        /** 已完工逐件返工的三域原单，仅供核账。完工前为空，审批仍使用原冻结依据。 */
        @Schema(description = "逐件返工完工、复检和计划原回执")
        private ReworkCompletionEvidence pieceReworkCompletion;
    }

    /**
     * @param execution MES 完工与本笔报工的绑定及发送状态
     * @param quality QMS 的原协调单和复检证据
     * @param plan PLAN 的原完工来源分录
     */
    public record ReworkCompletionEvidence(CompletionReceipt execution, CompletionReceipt quality,
                                           CompletionReceipt plan) {
    }

    /**
     * @param phase 对应域核实的原件阶段，用于定位缺证与在途
     * @param message 阶段业务说明
     * @param receiptId 本域原回执主键，尚无回执为空
     * @param requestId 本域原命令编号，未冻结时为空
     * @param inspectionId QMS 复检任务主键，其余域为空
     * @param issueNo 本件原来源计划号，其余域为空
     * @param orderId QMS 原返工协调单主键，其余域为空
     * @param ncrId 原不合格品单主键，其余域为空
     * @param ncrDetailId 原件的 NCR 分类明细主键，其余域为空
     */
    public record CompletionReceipt(String phase, String message, String receiptId, String requestId,
                                    String inspectionId, String issueNo, String orderId,
                                    String ncrId, String ncrDetailId) {
    }

    /**
     * @param canonical 退件复核时使用的原件规范码
     * @param originalStockId 退件回到的原锁定库存主键，十进制文本
     * @param resultStockId 被冲销的返工产出库存主键，十进制文本
     * @param issueNo 此件原来源计划号
     */
    public record PieceRework(String canonical, String originalStockId, String resultStockId, String issueNo) {
    }

    /**
     * 原报工在所有当前包装内容行中的分布，各数量均以原报工单位计。
     * @param packed 仍在封箱内的数量
     * @param staged 已报工、尚未封箱的数量
     * @param unpacked 拆出后仍可用的数量
     * @param gap 无法按原报工核平的原因，此时三个数量均为空
     * @param boxes 能从原报工核平的当前箱码及其中属于本报工的数量
     */
    @Schema(description = "本笔报工的包装数量分布")
    public record PackingBalance(String packed, String staged, String unpacked, String gap, List<PackedBox> boxes) {
        /** 保留原有调用合同，缺少成员依据时不推测所在箱。 */
        public PackingBalance(String packed, String staged, String unpacked, String gap) {
            this(packed, staged, unpacked, gap, List.of());
        }
    }

    /**
     * @param code 当前实际箱码，按原文查箱
     * @param quantity 本笔报工在该箱内的数量，以原报工单位表示
     */
    public record PackedBox(String code, String quantity) {
    }

    @Data
    @Accessors(chain = true)
    public static class Detail {
        private MesReportReverseRequestEntity request;
        @Schema(description = "原申请证据协议，不取当前预览的版本")
        private String evidenceVersion;
        @Schema(description = "原节点申请正文中的冻结范围；历史协议为空，不回填当前节点")
        private List<NodeScope> frozenNodeScopes;
        /** 本次批准在各原质检退件上实际使用的份额，按阶段分别核对。 */
        @Schema(description = "已入账的原退件分摊，数量按报工原单位计")
        private List<ReturnAllocation> returnAllocations;
        private Evidence currentEvidence;
        /** 本人已冻结、待按原号恢复的完工撤回。其他岗位只查看原审批及回执。 */
        @Schema(description = "待按原号恢复的本人完工撤回复核")
        private PendingRecallReview pendingRecallReview;
        private List<MesReportReverseOperationEntity> operations;
        private List<com.kitex.mom.mes.entity.MesReportReverseScopeEntity> scopes;
    }

    /**
     * @param operationRequestId 原异岗批准号，提交超时或关闭页面后仍沿用
     * @param reason 原批准原因，恢复时保持原文
     */
    public record PendingRecallReview(String operationRequestId, String reason) {
    }

    /**
     * @param requestId 本次实际三域撤回原号
     * @param approvalId MES 原批准申请主键文本
     * @param reportId MES 实际报工主键文本
     * @param caseRequestId QMS 原返工协调编号
     * @param inspectionId 原等待复检任务主键文本
     * @param completionReceiptId QMS 完工收件主键文本
     * @param planReceiptId PLAN 原完工收件主键文本
     * @param planRequestId PLAN 原完工请求号
     * @param issueNo 本件来源计划号
     */
    public record RecallExecution(String requestId, String approvalId, String reportId, String caseRequestId,
                                  String inspectionId, String completionReceiptId, String planReceiptId,
                                  String planRequestId, String issueNo) {
    }

    /**
     * 含检报工一次核减在原退件上的实际分摊。
     * @param taskId 原质检任务主键，按十进制文本传输
     * @param withdrawalVersion 原退件序号
     * @param quantity 本次使用的整件数
     */
    public record ReturnAllocation(@Schema(description = "原质检任务") String taskId,
                                   @Schema(description = "原退件序号") int withdrawalVersion,
                                   @Schema(description = "核减件数") int quantity) {
    }

    /**
     * 链式影响预览中的最小可核对报工事实。
     */
    @Data
    @Accessors(chain = true)
    public static class ChainReport {
        private Long reportId;
        private String arrangeCode;
        private String produceTaskCode;
        @Schema(description = "本次取证的实际执行协议；空表示历史合同")
        private String routeExecutionSchemaVersion;
        @Schema(description = "本次取证的原实际路线节点，不表示历史申请已冻结此字段")
        private String sourceRouteNodeCode;
        private String routeCode;
        private String routeName;
        private Integer routeOrder;
        private BigDecimal reportNum;
        private LocalDateTime reportTime;
    }

    /**
     * 原申请正文中的只读节点范围，长整型ID以文本传输。
     */
    @Data
    @Accessors(chain = true)
    public static class NodeScope {
        @Schema(description = "原报告ID文本")
        private String reportId;
        @Schema(description = "原派工ID文本")
        private String arrangeId;
        @Schema(description = "原派工编码")
        private String arrangeCode;
        @Schema(description = "原实际工序任务编码")
        private String produceTaskCode;
        @Schema(description = "主工序编码，不作为节点身份")
        private String routeCode;
        @Schema(description = "原冻结路线节点编码")
        private String sourceRouteNodeCode;
    }
}
