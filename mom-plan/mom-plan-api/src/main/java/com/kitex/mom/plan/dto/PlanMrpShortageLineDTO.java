package com.kitex.mom.plan.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Data
@Accessors(chain = true)
public class PlanMrpShortageLineDTO {
    private Long mrpId;
    /**
     * 精确Agent范围下的产品需求主键；旧问数兼容范围可以为空。
     */
    private Long planDemandId;
    private String planDemandNo;
    private String saleOrderCode;
    private String materialCode;
    private String materialName;
    private String materialUnit;
    private String materialSpec;
    private String demandWarehouseCode;
    private String demandWarehouseName;
    private BigDecimal grossDemandNum;
    private BigDecimal allocatedNum;
    private String mrpRunNo;
    private Integer inventoryAllocationPriority;
    private Integer inventoryAllocationSequence;
    private BigDecimal inventoryPeggedNum;
    private String inventoryPeggingStatus;
    private String inventoryPeggingFingerprint;
    private BigDecimal shortageNum;
    /** MRP 原行记录的剩余需求量，单位同 materialUnit。来料核对需要区分原值为空与旧分析口径的零。 */
    @JsonIgnore
    private BigDecimal recordedRemainingDemandNum;
    private String readinessStatus;
    private String substituteStatus;
    private String substituteSuggestion;
    /** 精确需求取证时原行是否保有非负剩余需求，防止旧派生零被当作齐套。 */
    private Boolean remainingDemandKnown;
    /** 本次核对剩余量、批准分配及原预留时发现的待办原因；为空仅表示这些检查未发现异常。 */
    private String materialEvidenceGap;
    /** 已批准行的分配数量、比例及原预留是否可核；未批准或旧版回执为空。 */
    private Boolean approvedAllocationVerified;
    /** 该次有效决策保存的替代分配，仅返回生产追溯需要的字段。 */
    private List<ApprovedAllocation> approvedAllocations;

    /**
     * @param materialCode 获准使用的替代物料编码
     * @param unit 替代实物计量单位
     * @param ratio 每单位需求对应替代料数量
     * @param requirementQty 此分配覆盖的需求当量，单位同原料
     * @param actualQty 批准使用的实物数量，单位同替代料
     */
    public record ApprovedAllocation(String materialCode, String unit, String ratio, String requirementQty, String actualQty) {
    }

    private String reservationNo;
    private String reservationStatus;
    private Boolean reservationHealthy;
    private String reservationRisk;
    private String mainReservationNo;
    private String mainReservationStatus;
    private Boolean mainReservationHealthy;
    private String mainReservationRisk;
    private LocalDate demandDate;
    private LocalDate plannedReleaseDate;
    private LocalDate expectedSupplyDate;
    private LocalDateTime expectedSupplyTime;
    /**
     * MINUTE、DATE_END或INVENTORY_NOW。
     */
    private String supplyTimePrecision;
    private String supplyDateBasis;
    private String supplyType;
    private String supplyPlanStatus;
    private String supplyPlanNos;
    private BigDecimal plannedSupplyNum;
    private BigDecimal orderedSupplyNum;
    private BigDecimal arrivedSupplyNum;
    private BigDecimal openOrderedSupplyNum;
    private BigDecimal pendingApprovalSupplyNum;
    private BigDecimal confirmedSupplyNum;
    private BigDecimal overdueCommittedSupplyNum;
    private String supplierCommitmentStatus;
    private String supplierCommitmentNos;
    private String operationImpactStatus;
    private Boolean operationImpactEvidenceComplete;
    private Integer impactedOperationCount;
    private String firstImpactedProcessCode;
    private String firstImpactedProcessName;
    private LocalDateTime firstImpactedStartTime;
    private List<PlanMrpImpactedOperationDTO> impactedOperations;
    private Boolean supplyEvidenceComplete;
    private String crossWarehouseTransferStatus;
    private Boolean crossWarehouseTransferEvidenceComplete;
    private BigDecimal targetInTransitTransferNum;
    private BigDecimal appliedInTransitTransferNum;
    private BigDecimal suggestedTransferNum;
    private BigDecimal transferUncoveredNum;
    private String transferEvidenceFingerprint;
    private List<PlanMrpTransferSuggestionDTO> transferSuggestions;
    private Integer minOrderQuantity;
    private Integer lotSize;
    private BigDecimal purchaseUncoveredNum;
    private BigDecimal recommendedPurchaseNum;
    private Boolean purchaseEvidenceComplete;
    private String purchaseEvidenceStatus;
    private String purchaseEvidenceGap;
    private List<PlanMrpPurchaseCandidateDTO> purchaseCandidates;
    private String recommendedActionCode;
    private String recommendedAction;
}
