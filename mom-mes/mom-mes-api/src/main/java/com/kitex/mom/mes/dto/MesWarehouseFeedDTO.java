package com.kitex.mom.mes.dto;

import com.kitex.mom.mes.entity.MesMaterialReturnOperationEntity;
import com.kitex.mom.mes.entity.MesWarehouseStockFeedJudgeEntity;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.util.List;

/**
 * 生产退料
 *
 * @author kitex
 * @since 2025-04-09
 */
@Data
public class MesWarehouseFeedDTO {

    /** 操作人选中的原线边库存主键，按组退散料时为空。 */
    @Schema(description = "指定退回的原线边库存行")
    private Long sourceStockId;

    /** 原库存行上的实物码，按原签收判定是否为单件。 */
    @Schema(description = "原线边库存条码")
    private String returnBarcode;

    /** 原仓储签收已证明是单件，退料和收货数量固定为 1。 */
    @Schema(description = "是否按原签收序列号整件退回")
    private Boolean wholePiece;

    @Schema(description = "线边库存来源领料/签收单号")
    private String billNo;

    /**
     * 物料编码
     */
    @Schema(description = "物料编码")
    private String matCode;

    @Schema(description = "WMS物料预留单号")
    private String reservationNo;

    @Schema(description = "BOM需求物料编码")
    private String requirementMatCode;

    @Schema(description = "BOM需求物料名称")
    private String requirementMatName;

    @Schema(description = "是否为替代料")
    private Boolean substituteFlag;

    @Schema(description = "替代比例")
    private BigDecimal substituteRatio;

    /**
     * 物料名称
     */
    @Schema(description = "物料名称")
    private String matName;

    @Schema(description = "规格型号")
    private String matSpec;

    /**
     * 批次号
     */
    @Schema(description = "批次号")
    private String matBatch;

    /**
     * 单位
     */
    @Schema(description = "单位")
    private String matUnit;


    /**
     * 供应商编码
     */
    @Schema(description = "供应商编码")
    private String supplierCode;

    /**
     * 供应商名称
     */
    @Schema(description = "供应商名称")
    private String supplierName;

    /**
     * 仓库编码
     */
    @Schema(description = "仓库编码")
    private String warehouseCode;

    /**
     * 仓库名称
     */
    @Schema(description = "仓库名称")
    private String warehouseName;

    @Schema(description = "线边库位编码")
    private String siteCode;

    @Schema(description = "线边库位名称")
    private String siteName;

    /**
     * 数量
     */
    @Schema(description = "数量")
    private BigDecimal num;

    private String judgeStatus;

    private String taskCode;

    private String reason;

    private BigDecimal backNum;

    private String factoryCode;

    @Schema(description = "提交永久幂等请求号")
    private String requestId;

    @Schema(description = "预览取得的来源事实指纹")
    private String expectedEvidenceFingerprint;

    /**
     * 受控退料资格、数量和冻结证据。
     */
    @Data
    @Accessors(chain = true)
    public static class Evidence {
        private MesWarehouseFeedDTO source;
        private String evidenceFingerprint;
        private String evidenceSnapshot;
        private BigDecimal availableQuantity;
        /** 含单件或不同计量单位时可选择的实际库存行，重新预览后才能提交。 */
        @Schema(description = "待核对的线边实物")
        private List<StockOption> stockOptions;
        private Boolean eligible;
        private List<String> blockers;
        private MesWarehouseStockFeedJudgeEntity activeRequest;
    }

    /**
     * 退料申请、实时事实和不可变操作履历。
     */
    @Data
    @Accessors(chain = true)
    public static class Detail {
        private MesWarehouseStockFeedJudgeEntity request;
        private Evidence currentEvidence;
        private List<MesMaterialReturnOperationEntity> operations;
    }

    /**
     * 审批转出时登记的线边实物流水。数量均按该行原单位使用普通十进制文本传递，旧流水的缺项保留为空。
     *
     * @param id 原线边出库流水主键
     * @param requestId 对应退料申请主键
     * @param sourceStockId 被扣减的原线边库存行
     * @param materialReceiptId 该库存的原 MES 签收主键
     * @param matCode 实际转出物料
     * @param matBatch 实际转出批次
     * @param matBarcode 实物原码，可能是序列号或普通包装码
     * @param matUnit 转出时记录的计量单位
     * @param operateNum 本笔转出数量
     * @param stockBeforeNum 扣减前的原行结存
     * @param stockAfterNum 扣减后的原行结存
     */
    @Schema(description = "生产退料的实际线边转出流水")
    public record OutboundLine(Long id, Long requestId, Long sourceStockId, Long materialReceiptId,
                               String matCode, String matBatch, String matBarcode, String matUnit,
                               String operateNum, String stockBeforeNum, String stockAfterNum) {
    }

    /**
     * 线边退料的库存行候选，保留条码、原单位和可见结存。
     * @param stockId 来源库存行
     * @param barcode 库存条码，旧行可空
     * @param unit 库存原单位
     * @param quantity 行结存，按原单位
     * @param wholePiece 原签收是否确认整件身份
     */
    public record StockOption(Long stockId, String barcode, String unit, BigDecimal quantity, boolean wholePiece) {
    }

    /** 本人退料申请的认证上下文，不作为客户端指定组织的入口。 */
    public record SubmissionContext(String version, String tenantId, String factoryCode, String actorUserId, String actorCode) { }
    /** 查询无记录仅代表当前观察，不代表旧请求已终止。 */
    public record Submission(String version, SubmissionContext context, String requestId, MesWarehouseStockFeedJudgeEntity request) { }

}
