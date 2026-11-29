package com.kitex.mom.plan.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.kitex.mom.plan.entity.PlnSchedulingBatchAllocationEntity;
import com.kitex.mom.plan.entity.PlnSchedulingBatchEntity;
import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** 排产批次及其冻结的来源数量账，保留数值接口并提供终端展示所需的精确文本。 */
@Data
@Accessors(chain = true)
public class PlnSchedulingBatchLedgerDTO {
    /** 排产任务主键。 */
    private Long taskId;
    /** 原计划总量。 */
    private BigDecimal sourceQuantity;
    /** 已分配到各执行批次的来源总量。 */
    private BigDecimal allocatedQuantity;
    /** 执行批次头数量之和。 */
    private BigDecimal batchQuantity;
    /** 原计划、来源分配和批次头三者数量是否一致。 */
    private Boolean quantityBalanced;
    /** 调整时用于检查原批次数量是否已变化。 */
    private String quantityFingerprint;
    /** 按执行顺序列出的各个批次。 */
    private List<Batch> batches;

    /** 原计划总量的普通十进制文本。 */
    public String getSourceQuantityText() {
        return text(sourceQuantity);
    }

    /** 分配总量的普通十进制文本。 */
    public String getAllocatedQuantityText() {
        return text(allocatedQuantity);
    }

    /** 批次总量的普通十进制文本。 */
    public String getBatchQuantityText() {
        return text(batchQuantity);
    }

    private static String text(BigDecimal quantity) {
        return quantity == null ? null : quantity.stripTrailingZeros().toPlainString();
    }

    /**
     * Web 查看和编辑共用的来源行，历史查看只取冻结的数量文本。与历史分配实体分开，避免改变原分配快照和指纹。
     * @param issueId 来源计划主键文本
     * @param issueNo 来源计划号
     * @param productCode 生产物料编码
     * @param issueQuantitySnapshot 原计划基本单位数量
     * @param quantity 本批已分配的基本单位数量
     * @param allocationSeq 冻结的批内分配顺序
     * @param demandWarehouseCode 来源计划的需求仓
     * @param inboundAllocationMode 编辑时观察到的分摊方式，保存时重新核验
     */
    public record SourceRow(String issueId, String issueNo, String productCode, String issueQuantitySnapshot,
                            String quantity, Integer allocationSeq, String demandWarehouseCode, String inboundAllocationMode) {
    }

    @Data
    @Accessors(chain = true)
    public static class Batch {
        /** 原执行批次。 */
        private PlnSchedulingBatchEntity header;

        /** 原批次的来源分配实体，沿用既有接口。 */
        private List<PlnSchedulingBatchAllocationEntity> allocations;

        /** 编辑时核对的当前产品口径，历史账不依赖当前物料档案。 */
        @JsonIgnore
        private Map<String, String> materialModes = Map.of();

        /** 本批的冻结数量文本，避免前端大数舍入。 */
        public String getPlannedQuantityText() {
            return header == null ? null : text(header.getPlannedQuantity());
        }

        /** 按原分配顺序展示。仅编辑入口附带当前物料口径。 */
        public List<SourceRow> getSourceRows() {
            if (allocations == null) {
                return List.of();
            }
            return allocations.stream().map(row -> new SourceRow(row.getIssueId().toString(), row.getIssueNo(),
                    row.getProductCode(), text(row.getIssueQuantitySnapshot()), text(row.getAllocatedQuantity()),
                    row.getAllocationSeq(), row.getDemandWarehouseCode(), row.getProductCode() == null ? null
                            : materialModes.get(row.getProductCode()))).toList();
        }
    }
}
