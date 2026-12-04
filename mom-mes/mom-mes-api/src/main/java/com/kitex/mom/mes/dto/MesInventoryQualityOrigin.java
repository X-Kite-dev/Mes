package com.kitex.mom.mes.dto;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.entity.MesInventoryQualityCaseEntity;

/**
 * 质量案件真实来源的独立类型合同；类型由MES权威事实确定，不相信客户端标签。
 */
public final class MesInventoryQualityOrigin {
    public static final String TRANSFER_RESOURCE = "MES_WIP_TRANSFER";
    public static final String PRODUCTION_RESOURCE = "MES_PRODUCTION_NG";
    public static final String TRANSFORM_RESOURCE = "MES_TRANSFORM_NG";
    public static final String TRANSFORM_ORIGIN = "TRANSFORM_NG";
    public static final String REMOVED_COMPONENT_RESOURCE = "MES_REWORK_COMPONENT";
    public static final String REMOVED_COMPONENT_ORIGIN = "REWORK_COMPONENT";

    private MesInventoryQualityOrigin() {
    }

    public static boolean isMesResource(String resourceType) {
        return TRANSFER_RESOURCE.equals(resourceType) || PRODUCTION_RESOURCE.equals(resourceType)
                || TRANSFORM_RESOURCE.equals(resourceType) || REMOVED_COMPONENT_RESOURCE.equals(resourceType);
    }

    /** 只有原地放行或报废适用于转换产出和返工拆下件。 */
    public static boolean normalDispositionOnly(String resourceType) {
        return TRANSFORM_RESOURCE.equals(resourceType) || REMOVED_COMPONENT_RESOURCE.equals(resourceType);
    }

    /**
     * 旧originType=NULL仅解析为TRANSFER，不补写旧raw/SHA或类型列。
     */
    public static String resourceType(MesInventoryQualityCaseEntity source) {
        if (source == null) throw new CheckedException("MES权威质量案件为空");
        boolean transfer = source.getOriginType() == null || "TRANSFER".equals(source.getOriginType());
        if (transfer && source.getTransferId() != null && source.getReceiptId() != null
                && source.getSourceReportId() != null && source.getSourceStockId() != null
                && source.getSourceUnqualifiedReportId() == null && source.getProductionNgCaptureId() == null
                && source.getInitialInflowId() == null) return TRANSFER_RESOURCE;
        if ("PRODUCTION_NG".equals(source.getOriginType()) && source.getTransferId() == null
                && source.getReceiptId() == null && source.getSourceReportId() == null && source.getSourceStockId() == null
                && source.getSourceUnqualifiedReportId() != null && source.getProductionNgCaptureId() != null
                && source.getInitialInflowId() != null) return PRODUCTION_RESOURCE;
        if (TRANSFORM_ORIGIN.equals(source.getOriginType()) && source.getTransferId() == null
                && source.getReceiptId() == null && source.getSourceReportId() == null
                && source.getSourceStockId() == null && source.getSourceUnqualifiedReportId() == null
                && source.getProductionNgCaptureId() == null && source.getInitialInflowId() != null
                && source.getPhysicalTransformOutputId() != null) {
            return TRANSFORM_RESOURCE;
        }
        if (REMOVED_COMPONENT_ORIGIN.equals(source.getOriginType()) && source.getTransferId() == null
                && source.getReceiptId() == null && source.getSourceReportId() == null && source.getSourceStockId() == null
                && source.getSourceUnqualifiedReportId() == null && source.getProductionNgCaptureId() == null
                && source.getPhysicalTransformOutputId() == null && source.getInitialInflowId() != null
                && source.getRemovedComponentSwapId() != null) {
            return REMOVED_COMPONENT_RESOURCE;
        }
        throw new CheckedException("MES案件来源不完整或两种来源混用，禁止降级为转运或普通WMS案件");
    }

    public static String requestId(MesInventoryQualityCaseEntity source) {
        return switch (resourceType(source)) {
            case PRODUCTION_RESOURCE -> "MES-NG-CASE:" + source.getId();
            case TRANSFORM_RESOURCE -> "MES-TRANSFORM-NG-CASE:" + source.getId();
            case REMOVED_COMPONENT_RESOURCE -> "MES-REWORK-COMPONENT-CASE:" + source.getId();
            default -> "MES-WIP-CASE:" + source.getId();
        };
    }

    /**
     * 返回已提交的初始隔离凭证。转运使用实收回执，生产或转换不良使用实际入库流水。
     */
    public static Long initialProofId(MesInventoryQualityCaseEntity source) {
        return TRANSFER_RESOURCE.equals(resourceType(source)) ? source.getReceiptId() : source.getInitialInflowId();
    }
}

