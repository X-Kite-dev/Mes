package com.kitex.mom.wms.agent.controller;

import com.kitex.common.core.util.R;
import com.kitex.common.security.annotation.Inner;
import com.kitex.mom.wms.agent.dto.*;
import com.kitex.mom.wms.agent.model.WmsMoveBalance;
import com.kitex.mom.wms.agent.model.WmsStockNonQualityEffects;
import com.kitex.mom.wms.agent.service.*;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * WMS 面向智能体的受控只读语义查询。
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/wmsAgentQuery")
public class WmsAgentQueryController {

    private final WmsRepairVoucherService repairVouchers;
    private final WmsMoveBalanceService moveBalanceService;
    private final WmsInventoryHealthQueryService inventoryHealthService;
    private final WmsBatchStockTraceQueryService batchStockTraceService;
    private final WmsStockDispositionQueryService stockDispositionService;
    private final WmsStockDispositionReceiptService stockDispositionReceiptService;
	private final WmsStockNonQualityEffectService stockNonQualityEffectService;
    private final WmsPurchaseReceiptAvailabilityService purchaseReceiptAvailabilityService;

    /** 核对明确选择的仓库原单，服务逐仓核验流水查看权限。 */
    @Inner
    @PostMapping("/internal/repair-stock-vouchers")
    public R<WmsRepairVoucherService.Evidence> repairVouchers(@Valid @RequestBody WmsRepairVoucherService.Query query) {
        return R.ok(repairVouchers.read(query));
    }

    /** 原调查的仓内移动与余量对账，仓库级移库查看权限在服务端按来源仓核验。 */
    @Inner
    @PostMapping("/internal/stock-move-balance")
    @PreAuthorize("@pms.hasPermission('wms_wmsLiveStock_view')")
    public R<WmsMoveBalance.Evidence> stockMoveBalance(@Valid @RequestBody WmsMoveBalance.Query query) {
        return R.ok(moveBalanceService.read(query));
    }

    @Inner
    @PostMapping("/internal/inventory-health")
    @PreAuthorize("@pms.hasPermission('wms_wmsLiveStock_view')")
    public R<WmsInventoryHealthDTO.Evidence> inventoryHealth(
            @Valid @RequestBody WmsInventoryHealthDTO.Query query) {
        return R.ok(inventoryHealthService.query(query));
    }

    @Inner
    @PostMapping("/internal/batch-stock-trace")
    @PreAuthorize("@pms.hasPermission('wms_wmsLiveStock_view')")
    public R<WmsBatchStockTraceDTO.Evidence> batchStockTrace(
            @Valid @RequestBody WmsBatchStockTraceDTO.Query query) {
        return R.ok(batchStockTraceService.query(query));
    }

    /**
     * 精确库存行取证只按WMS实际库存查看权限开放，不复用工厂级问数权限别名。
     */
    @Inner
    @PostMapping("/internal/stock-disposition")
    @PreAuthorize("@pms.hasPermission('wms_wmsLiveStock_view')")
    public R<WmsStockDispositionDTO.Evidence> stockDisposition(
            @Valid @RequestBody WmsStockDispositionDTO.Query query) {
        return R.ok(stockDispositionService.query(query));
    }

    /**
     * 正式质量库存事务含来源案件和实物执行单，额外要求该岗位具备事务台账查看权。
     */
    @Inner
    @PostMapping("/internal/stock-disposition-receipts")
    @PreAuthorize("@pms.hasPermission('wms_wmsLiveStock_view') and @pms.hasPermission('wmsQualityStatus:show')")
    public R<WmsStockDispositionReceiptDTO.Evidence> stockDispositionReceipts(
            @Valid @RequestBody WmsStockDispositionReceiptDTO.Query query) {
        return R.ok(stockDispositionReceiptService.query(query));
    }

	/**
	 * 按原调查库存主键读取真实普通调拨和盘点损益。服务核实名工厂及各正式单据的实际仓权限。
	 *
	 * @param query 已冻结的原库存物性、仓位、取证时点及库存单位数量
	 * @return 实时原行和有精确来源的非质量实物凭证，证据缺口随结果返回
	 */
	@Inner
	@PostMapping("/internal/stock-non-quality-effects")
	@PreAuthorize("@pms.hasPermission('wms_wmsLiveStock_view')")
	public R<WmsStockNonQualityEffects.Evidence> stockNonQualityEffects(
			@Valid @RequestBody WmsStockNonQualityEffects.Query query) {
		return R.ok(stockNonQualityEffectService.read(query));
	}

    /**
     * 来料可用Agent按采购收料来源主键读取通知、正式入库和当前库存证据。
     */
    @Inner
    @PostMapping("/internal/purchase-receipt-availability")
    @PreAuthorize("@pms.hasPermission('wms_wmsInNotice_view') and @pms.hasPermission('wms_wmsLiveStock_view')")
    public R<WmsPurchaseReceiptAvailabilityDTO.Evidence> purchaseReceiptAvailability(
            @Valid @RequestBody WmsPurchaseReceiptAvailabilityDTO.Query query) {
        return R.ok(purchaseReceiptAvailabilityService.query(query));
    }

}
