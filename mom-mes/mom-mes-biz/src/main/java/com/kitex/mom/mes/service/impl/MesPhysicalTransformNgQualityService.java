package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.dto.MesInventoryQualityOrigin;
import com.kitex.mom.mes.entity.MesCaseDispositionReceiptEntity;
import com.kitex.mom.mes.entity.MesInventoryQualityCaseEntity;
import com.kitex.mom.mes.entity.MesPhysicalTransformExecutionEntity;
import com.kitex.mom.mes.entity.MesPhysicalTransformOutputEntity;
import com.kitex.mom.mes.entity.MesWarehouseInoutEntity;
import com.kitex.mom.mes.entity.MesWarehouseLiveStockEntity;
import com.kitex.mom.mes.mapper.MesInventoryQualityCaseMapper;
import com.kitex.mom.mes.mapper.MesPhysicalTransformExecutionMapper;
import com.kitex.mom.mes.mapper.MesPhysicalTransformOutputMapper;
import com.kitex.mom.mes.mapper.MesWarehouseInoutMapper;
import com.kitex.mom.mes.mapper.MesWarehouseLiveStockMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.TreeMap;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/**
 * 将正式转换的不良产出接入原库存质量案件。首次隔离和后续处置只登记本实物的数量。
 */
@Service
@RequiredArgsConstructor
public class MesPhysicalTransformNgQualityService {
    private static final String EVIDENCE_VERSION = "MES_TRANSFORM_NG_QUALITY_V1";
    static final String QUARANTINE_FLOW = "transform_ng_quarantine";
    private static final String DISPOSITION_FLOW = "transform_ng_disposition";
    private static final String RELEASE_FLOW = "transform_ng_release";

    private final MesActualFactoryAccessService access;
    private final MesInventoryQualityCaseMapper cases;
    private final MesPhysicalTransformExecutionMapper executions;
    private final MesPhysicalTransformOutputMapper outputs;
    private final MesWarehouseLiveStockMapper stocks;
    private final MesWarehouseInoutMapper flows;
    private final MesPhysicalTransformCodec codec;

    /**
     * 以本次已落账的转换执行、产出、隔离库存和初始入账创建独立案件。同一事务失败时撤回整套转换写入。
     */
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public void open(long caseId, long executionId, long outputId, long stockId, long inflowId, String reason) {
        String factory = access.require("write");
        Long tenant = TenantContextHolder.getTenantId();
        var operator = SecurityUtils.getUser();
        var stock = stocks.selectById(stockId);
		var output = outputs.exactOutput(outputId, tenant, factory);
        var execution = executions.selectById(executionId);
        var inflow = flows.selectById(inflowId);
        require(operator != null && Objects.equals(caseId, stock == null ? null : stock.getQualityCaseId())
                && matchesSource(tenant, factory, stock, output, execution, inflow),
                "转换不良初始库存、产出及入账事实不完整");
        require(Objects.equals(execution.getActorId(), operator.getId())
                && Objects.equals(execution.getActorCode(), operator.getUsername())
                && sameQuantity(stock.getNum(), output.getQuantity()) && "0".equals(stock.getDelFlag())
                && reason != null && !reason.isBlank() && reason.length() <= 500,
                "转换不良案件须由本次实际操作人按初始隔离量和原原因登记");

        var qualityCase = new MesInventoryQualityCaseEntity();
        qualityCase.setId(caseId);
        qualityCase.setTenantId(tenant);
        qualityCase.setFactoryCode(factory);
        qualityCase.setOriginType(MesInventoryQualityOrigin.TRANSFORM_ORIGIN);
        qualityCase.setPhysicalTransformOutputId(outputId);
        qualityCase.setInitialInflowId(inflowId);
        qualityCase.setStockId(stockId);
        qualityCase.setReceiverId(operator.getId());
        qualityCase.setReceiverCode(operator.getUsername());
        qualityCase.setQuantity(output.getQuantity());
        qualityCase.setMatCode(stock.getMatCode());
        qualityCase.setMatName(stock.getMatName());
        qualityCase.setMatBatch(stock.getMatBatch());
        qualityCase.setMatBarcode(stock.getMatBarcode());
        qualityCase.setMatUnit(stock.getMatUnit());
        qualityCase.setLocationCode(stock.getPhysicalLocationCode());
        qualityCase.setLocationName(stock.getPhysicalLocationName());
        qualityCase.setExceptionType(MesInventoryQualityOrigin.TRANSFORM_ORIGIN);
        qualityCase.setReason(reason);
        qualityCase.setSegregationEvidence("转换产出 " + outputId + "；初始隔离流水 " + inflowId);
        qualityCase.setSourceSnapshot(snapshot(qualityCase, output, stock));
        qualityCase.setCreateBy(operator.getUsername());
        qualityCase.setDelFlag("0");
        require(cases.insert(qualityCase) == 1, "转换不良隔离案件未完整保存，整次转换回滚");
    }

    /**
     * 每次登记NCR或办理案件时回读原产出。按原实物对象确定是否只能整件处置。
     */
    public boolean validateOrigin(MesInventoryQualityCaseEntity qualityCase, MesWarehouseLiveStockEntity root) {
        String factory = access.require("write");
        Long tenant = TenantContextHolder.getTenantId();
        Long outputId = cases.transformOutputId(tenant, factory, qualityCase.getId());
        require(outputId != null, "原转换不良案件缺少实际产出关联");
        qualityCase.setPhysicalTransformOutputId(outputId);
		var output = outputs.exactOutput(outputId, tenant, factory);
        var execution = output == null ? null : executions.selectById(output.getExecutionId());
        var inflow = flows.selectById(qualityCase.getInitialInflowId());
        require(MesInventoryQualityOrigin.TRANSFORM_RESOURCE.equals(MesInventoryQualityOrigin.resourceType(qualityCase))
                && root != null && Objects.equals(root.getQualityCaseId(), qualityCase.getId())
                && matchesSource(tenant, factory, root, output, execution, inflow)
                && Objects.equals(qualityCase.getReceiverId(), execution.getActorId())
                && Objects.equals(qualityCase.getReceiverCode(), execution.getActorCode())
                && sameQuantity(qualityCase.getQuantity(), output.getQuantity())
                && Objects.equals(qualityCase.getSourceSnapshot(), snapshot(qualityCase, output, root)),
                "原转换不良案件、隔离库存和永久原流水不一致");
        return "SN".equals(output.getObjectType());
    }

    /**
     * 由原案件处置事务登记实际出入账。仅批准的原隔离扣减生成出账，正常放行额外登记结果库存入账。
     */
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public void dispositionFlows(MesInventoryQualityCaseEntity qualityCase, MesWarehouseLiveStockEntity root,
                                 MesWarehouseLiveStockEntity released, MesCaseDispositionReceiptEntity receipt) {
        require(MesInventoryQualityOrigin.TRANSFORM_RESOURCE.equals(MesInventoryQualityOrigin.resourceType(qualityCase))
                && receipt.getBeforeQuantity().compareTo(receipt.getAfterQuantity()) > 0,
                "转换不良处置需有实际原隔离扣减");
        require(flows.insert(dispositionFlow(root, receipt, receipt.getBeforeQuantity(),
                receipt.getAfterQuantity(), "out", DISPOSITION_FLOW)) == 1, "转换不良扣减流水保存失败");
        if (released != null) {
            require(flows.insert(dispositionFlow(released, receipt, BigDecimal.ZERO,
                    released.getNum(), "in", RELEASE_FLOW)) == 1, "转换不良放行流水保存失败");
        }
    }

    private boolean matchesSource(Long tenant, String factory, MesWarehouseLiveStockEntity stock,
                                  MesPhysicalTransformOutputEntity output,
                                  MesPhysicalTransformExecutionEntity execution, MesWarehouseInoutEntity inflow) {
        return tenant != null && stock != null && output != null && execution != null && inflow != null
                && Objects.equals(stock.getTenantId(), tenant) && Objects.equals(output.getTenantId(), tenant)
                && Objects.equals(execution.getTenantId(), tenant) && Objects.equals(inflow.getTenantId(), tenant)
                && Objects.equals(stock.getFactoryCode(), factory) && Objects.equals(output.getFactoryCode(), factory)
                && Objects.equals(execution.getFactoryCode(), factory) && Objects.equals(inflow.getFactoryCode(), factory)
                && "APPLIED".equals(execution.getStatus()) && "NG".equals(output.getDisposition())
                && Objects.equals(output.getExecutionId(), execution.getId())
                && Objects.equals(stock.getId(), output.getResultStockId())
                && Objects.equals(stock.getPhysicalTransformOutputId(), output.getId())
                && stock.getSourceReportId() == null && stock.getProductionNgCaptureId() == null
                && "1".equals(stock.getStatus()) && "PENDING".equals(stock.getInspectionStatus())
                && "WIP".equals(stock.getMatDetailType()) && stock.getPhysicalConfirmedTime() != null
                && stock.getPhysicalLocationCode() != null && !stock.getPhysicalLocationCode().isBlank()
                && stock.getPhysicalLocationName() != null && !stock.getPhysicalLocationName().isBlank()
				&& Objects.equals(stock.getMatCode(), output.getOutputSpecKey() == null ? execution.getMaterialCode() : output.getMaterialCode())
                && Objects.equals(stock.getMatBarcode(), output.getIdentifier())
				&& Objects.equals(stock.getMatUnit(), output.getOutputSpecKey() == null ? execution.getOutputUnit() : output.getUnit())
                && Objects.equals(output.getInFlowId(), inflow.getId())
                && Objects.equals(inflow.getPhysicalTransformExecutionId(), execution.getId())
                && Objects.equals(inflow.getPhysicalTransformOutputId(), output.getId())
                && Objects.equals(inflow.getSourceStockId(), stock.getId())
                && Objects.equals(inflow.getMatCode(), stock.getMatCode())
                && Objects.equals(inflow.getMatBarcode(), stock.getMatBarcode())
                && Objects.equals(inflow.getMatUnit(), stock.getMatUnit()) && "IN".equals(inflow.getOperateType())
                && QUARANTINE_FLOW.equals(inflow.getBizType()) && "PENDING".equals(inflow.getInspectionStatus())
                && sameQuantity(inflow.getOperateNum(), output.getQuantity())
                && sameQuantity(inflow.getStockBeforeNum(), BigDecimal.ZERO)
                && sameQuantity(inflow.getStockAfterNum(), output.getQuantity());
    }

    private String snapshot(MesInventoryQualityCaseEntity qualityCase, MesPhysicalTransformOutputEntity output,
                            MesWarehouseLiveStockEntity stock) {
        var evidence = new TreeMap<String, String>();
        evidence.put("version", EVIDENCE_VERSION);
        evidence.put("tenantId", qualityCase.getTenantId().toString());
        evidence.put("factoryCode", qualityCase.getFactoryCode());
        evidence.put("executionId", output.getExecutionId().toString());
        evidence.put("outputId", output.getId().toString());
        evidence.put("caseId", qualityCase.getId().toString());
        evidence.put("stockId", stock.getId().toString());
        evidence.put("inflowId", qualityCase.getInitialInflowId().toString());
        evidence.put("objectType", output.getObjectType());
        evidence.put("quantity", codec.amount(output.getQuantity()));
        evidence.put("materialCode", stock.getMatCode());
        evidence.put("identifier", stock.getMatBarcode());
        evidence.put("unit", stock.getMatUnit());
        evidence.put("locationCode", stock.getPhysicalLocationCode());
        evidence.put("locationName", stock.getPhysicalLocationName());
        evidence.put("reason", qualityCase.getReason());
        return codec.snapshot(evidence);
    }

    private MesWarehouseInoutEntity dispositionFlow(MesWarehouseLiveStockEntity stock,
                                                     MesCaseDispositionReceiptEntity receipt, BigDecimal before,
                                                     BigDecimal after, String direction, String business) {
        var flow = new MesWarehouseInoutEntity();
        BeanUtils.copyProperties(stock, flow, "id", "createBy", "createTime", "updateBy", "updateTime", "delFlag",
                "physicalTransformOutputId");
        flow.setId(IdWorker.getId());
        flow.setSourceStockId(stock.getId());
        flow.setQualityDispositionReceiptId(receipt.getId());
        flow.setBillId(receipt.getId());
        flow.setResourceNo(receipt.getRequestId());
        flow.setStockBeforeNum(before);
        flow.setStockAfterNum(after);
        flow.setOperateNum(receipt.getQuantity());
        flow.setOperateType(direction);
        flow.setBizType(business);
        flow.setStockProofVersion("STOCK_LINE_V1");
        flow.setAllocationPolicy(EVIDENCE_VERSION);
        flow.setCreateBy(receipt.getOperatorCode());
        flow.setDelFlag("0");
        return flow;
    }

    private boolean sameQuantity(BigDecimal left, BigDecimal right) {
        return left != null && right != null && left.compareTo(right) == 0;
    }
}
