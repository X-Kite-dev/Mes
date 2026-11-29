package com.kitex.mom.mes.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 成品入库前按末工序报工计算的精确数量来源。
 */
@Data
@Accessors(chain = true)
public class MesTaskInWmsSourceDTO {
    /** 预览报工来源所属的实际租户主键文本。 */
    private String tenantId;

    /** 预览来源所属的实际工厂编码。 */
    private String factoryCode;

    /**
     * 生产工单主键。
     */
    @JsonSerialize(using = ToStringSerializer.class)
    private Long taskId;

    /**
     * 生产工单编码。
     */
    private String taskCode;

    /** APS 工单冻结的计划分摊方式名称，非批次工单为空。 */
    private String inboundAllocationLabel;

    /** 按工单冻结顺序列出本次预计分摊，含本次为零的来源。普通工单或无可入库量时为空列表。 */
    private List<PlanLine> planLines = List.of();

    /**
     * 同一预览快照下的来源计划数量，单位同成品，十进制原文保留八位小数精度。
     *
     * @param sequence 接单时冻结的来源顺序
     * @param issueNo 来源生产计划号
     * @param allocatedQuantityText 该计划在本批次分配的数量
     * @param bookedQuantityText 历次入库申请扣除红冲及作废后的净登记量
     * @param additionQuantityText 按当前数量预计由本次申请登记的增量
     */
    public record PlanLine(int sequence, String issueNo, String allocatedQuantityText,
            String bookedQuantityText, String additionQuantityText) {
    }

    /**
     * 用户本次准备入库的数量。
     */
    private BigDecimal requestQuantity;

    /** 本次预览对应的精确入库数量，供终端原样填入申请。 */
    public String getRequestQuantityText() {
        return requestQuantity == null ? null : requestQuantity.stripTrailingZeros().toPlainString();
    }

    /** 同一快照中工单尚待入库的账面数量，单位同工单。 */
    private String pendingQuantityText;

    /** 本次分配的末序报工共同冻结的基本单位编码。 */
    private String reportUnit;

    /**
     * 预览时工单累计已入库数量。
     */
    private BigDecimal currentInStockQuantity;

    /**
     * 预览时不可变来源明细累计数量，应与已入库数量相等。
     */
    private BigDecimal currentTrackedQuantity;

    /**
     * 本次来源分配的确定性SHA-256指纹，提交时必须原样带回。
     */
    private String evidenceFingerprint;

    /**
     * 按报工时间和主键稳定FIFO计算出的来源分配行。
     */
    private List<Line> lines;

    /**
     * 单条报工在本次入库中承担的数量。
     */
    @Data
    @Accessors(chain = true)
    public static class Line {
        /**
         * 原始报工主键。
         */
        @JsonSerialize(using = ToStringSerializer.class)
        private Long reportId;

        /**
         * 原始报工永久业务请求号。
         */
        private String reportRequestId;

        /**
         * 来源末工序派工单编码。
         */
        private String arrangeCode;

        /**
         * 来源末工序任务编码。
         */
        private String produceTaskCode;

        /**
         * 该报工为本次入库承担的数量。
         */
        private BigDecimal quantity;

        /** 本行分配量的十进制文本，避免前端显示时损失精度。 */
        public String getQuantityText() {
            return quantity == null ? null : quantity.stripTrailingZeros().toPlainString();
        }

        /** 原报工在预览时的质量可用总量，按 reportUnit 返回十进制文本。 */
        private String qualityAvailableQuantity;

        /** 此前已分配给入库申请并扣除已回写红冲的数量，单位同原报工。 */
        private String netAllocatedQuantity;

        /**
         * 预览时的质量数量状态。
         */
        private String qualityQuantityStatus;

        /**
         * 本报工实际依赖的QMS任务ID JSON数组。
         */
        private String qualityTaskIds;

        /**
         * QMS质量证据SHA-256指纹。
         */
        private String qualityEvidenceFingerprint;

        /**
         * 原始报工发生时间。
         */
        private LocalDateTime reportTime;

        /**
         * 原始报工核心事实指纹。
         */
        private String sourceFingerprint;
    }
}
