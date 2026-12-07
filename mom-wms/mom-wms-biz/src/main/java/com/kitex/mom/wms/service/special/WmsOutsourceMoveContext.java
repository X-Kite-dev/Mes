package com.kitex.mom.wms.service.special;

import com.kitex.mom.wms.entity.WmsInoutFlowEntity;
import com.kitex.mom.wms.entity.WmsLiveStockEntity;
import com.kitex.mom.wms.entity.WmsOutBillDetailEntity;
import com.kitex.mom.wms.entity.WmsOutBillEntity;
import com.kitex.mom.wms.service.special.WmsOutsourceMoveStore.Source;
import com.kitex.mom.wms.service.special.WmsOutsourceMoveStore.Staged;
import com.kitex.mom.wms.util.WmsStockOwnership;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

import static com.kitex.mom.wms.service.special.WmsSpecialRules.id;
import static com.kitex.mom.wms.service.special.WmsSpecialRules.require;
import static com.kitex.mom.wms.service.special.WmsSpecialRules.text;

/** 同事务冻结受保护原件的出库单及明细对象，供原生出库引擎复核和记录原件凭证。 */
public final class WmsOutsourceMoveContext {

	static final String DOCUMENT = "wms_outsource_move_518";
	static final String HANDOVER = "MES_HANDOVER";
	static final String RETURN = "SUPPLIER_RETURN";
	static final String BILL_TYPE = "other_outsource";
	private static final String QUALITY_SOURCE = "QMS_OUTSOURCE_DISPOSITION";
	private static final ThreadLocal<Bound> CURRENT = new ThreadLocal<>();

	private record Bound(WmsOutBillEntity bill, Map<WmsOutBillDetailEntity, Staged> details) {
	}

	private WmsOutsourceMoveContext() {
	}

	/**
	 * 仅绑定持锁事务内已经登记的出库单和逐行原件。
	 * 同单的普通退回明细不获得受保护库存权限。
	 */
	static <T> T execute(WmsOutBillEntity bill, Map<WmsOutBillDetailEntity, Staged> details, Supplier<T> work) {
		if (details.isEmpty()) {
			return work.get();
		}
		require(CURRENT.get() == null && TransactionSynchronizationManager.isActualTransactionActive(),
				"委外原件须由原仓同一事务登记并实际出库");
		var bound = new IdentityHashMap<WmsOutBillDetailEntity, Staged>(details);
		CURRENT.set(new Bound(bill, bound));
		try {
			checkBill(bill);
			return work.get();
		}
		finally {
			CURRENT.remove();
		}
	}

	/**
	 * 直接发车间主单只能使用本事务绑定的登记号。原申请退回保留原生主单和申请号。
	 *
	 * @param bill 原生出库引擎本次处理的主单对象
	 */
	public static void checkBill(WmsOutBillEntity bill) {
		var bound = CURRENT.get();
		if (bill == null || (bound == null && !DOCUMENT.equals(bill.getDocumentTable()))) {
			return;
		}
		require(bound != null && bound.bill() == bill && BILL_TYPE.equals(bill.getBillType())
						&& bill.getDetails() != null && TransactionSynchronizationManager.isActualTransactionActive(),
				"委外原件出库须从原外协申请办理");
		for (var entry : bound.details().entrySet()) {
			var movement = entry.getValue();
			var receipt = movement.source().receipt();
			boolean handover = HANDOVER.equals(movement.kind());
			require(bill.getDetails().stream().anyMatch(detail -> detail == entry.getKey())
							&& (handover ? DOCUMENT : WmsSpecialExecutionContext.DOCUMENT).equals(bill.getDocumentTable())
							&& Objects.equals(bill.getDocumentId(), handover ? movement.id() : id(receipt.orderId()))
							&& Objects.equals(bill.getTenantId(), id(receipt.tenantId()))
							&& receipt.factoryCode().equals(bill.getFactoryCode())
							&& receipt.warehouseCode().equals(bill.getWarehouseCode())
							&& (!handover || bill.getDetails().size() == 1),
					"委外原件明细与本次原仓或实际登记单据不一致");
		}
	}

	/**
	 * 精确扣库及草稿预检的专用许可。只有本事务绑定的同一明细及原库存能通过额外复核。
	 * 存在绑定但物理原件、余额或有效期不一致时拒绝写入。
	 *
	 * @param detail 原生出库引擎本次实际明细对象
	 * @param stock 当前读取的原库存，扣库时由原生流程持锁
	 * @return 是否属于本事务已登记的受保护原件明细
	 */
	public static boolean permits(WmsOutBillDetailEntity detail, WmsLiveStockEntity stock) {
		var movement = movement(detail);
		if (movement == null) {
			return false;
		}
		require(BILL_TYPE.equals(detail.getBillType()) && text(detail.getReservationNo()).isBlank()
						&& matches(movement.source(), stock)
						&& Objects.equals(detail.getSourceStockId(), stock.getId())
						&& detail.getMatNum() != null && Double.isFinite(detail.getMatNum())
						&& BigDecimal.valueOf(detail.getMatNum()).compareTo(movement.quantity()) == 0
						&& BigDecimal.valueOf(stock.getMatNum()).compareTo(movement.before()) == 0
						&& (!HANDOVER.equals(movement.kind()) || !expired(movement.source(), stock)),
				"本次登记与实际隔离库存、余额或有效期不符");
		return true;
	}

	/** 在实际精确扣减后记录签发任务、去向判定和原入库流水。 */
	public static void markFlow(WmsOutBillDetailEntity detail, WmsInoutFlowEntity flow) {
		var movement = movement(detail);
		if (movement == null) {
			return;
		}
		var receipt = movement.source().receipt();
		require(Objects.equals(flow.getSourceStockId(), id(receipt.stockId()))
						&& Objects.equals(flow.getBillDetailId(), detail.getId())
						&& Objects.equals(flow.getTenantId(), id(receipt.tenantId()))
						&& receipt.factoryCode().equals(flow.getFactoryCode())
						&& receipt.warehouseCode().equals(flow.getWarehouseCode())
						&& BigDecimal.valueOf(flow.getMatNum()).compareTo(movement.quantity()) == 0,
				"出库流水不属于本次签发的实际原件移动");
		String status = HANDOVER.equals(movement.kind()) ? "QUALIFIED" : "REJECTED";
		flow.setSourceFlowId(id(receipt.flowId()));
		flow.setStockProofType("OUTBOUND");
		flow.setQualitySourceType(QUALITY_SOURCE);
		flow.setQualitySourceId(Long.toString(movement.id()));
		flow.setQualityHoldNo(null);
		flow.setQualityTaskId(movement.qmsTaskId());
		flow.setQualityStatus(status);
		flow.setQualityResult(status);
	}

	private static Staged movement(WmsOutBillDetailEntity detail) {
		var bound = CURRENT.get();
		if (bound == null) {
			return null;
		}
		require(TransactionSynchronizationManager.isActualTransactionActive(), "委外原件出库事务无效");
		return bound.details().get(detail);
	}

	/** 只认原流水仍在库的隔离行，物料同名、同批或同条码不能替换该原件。 */
	static boolean matches(Source source, WmsLiveStockEntity stock) {
		var receipt = source.receipt();
		return stock != null && "0".equals(stock.getDelFlag()) && Integer.valueOf(1).equals(stock.getStatus())
				&& stock.getMatNum() != null && Double.isFinite(stock.getMatNum()) && stock.getMatNum() > 0
				&& BigDecimal.valueOf(stock.getMatNum()).compareTo(source.remaining()) == 0
				&& Objects.equals(stock.getId(), id(receipt.stockId()))
				&& Objects.equals(stock.getTenantId(), id(receipt.tenantId()))
				&& receipt.factoryCode().equals(stock.getFactoryCode())
				&& receipt.warehouseCode().equals(stock.getWarehouseCode())
				&& receipt.materialCode().equals(stock.getMatCode()) && receipt.unit().equals(stock.getMatUnit())
				&& receipt.supplierCode().equals(stock.getSupplierCode())
				&& text(receipt.batch()).equals(text(stock.getMatBatch()))
				&& text(receipt.barcode()).equals(text(stock.getMatBarcode()))
				&& receipt.serialManaged() == Boolean.TRUE.equals(stock.getSerialManaged())
				&& Objects.equals(stock.getSourceInBillId(), id(receipt.billId()))
				&& Objects.equals(stock.getSourceInBillDetailId(), id(receipt.billDetailId()))
				&& Objects.equals(text(receipt.producedAt()), Objects.toString(stock.getMatProduceDate(), ""))
				&& Objects.equals(source.expiresAt(), stock.getMatValidEndDate())
				&& source.stockInTime() != null && source.stockInTime().equals(stock.getInTime())
				&& WmsStockOwnership.isCompanyOwned(stock) && "1".equals(stock.getIsQualityTest())
				&& "ISOLATED".equals(stock.getQualityStatus()) && stock.getQualityResult() == null
				&& stock.getQualityTaskId() == null
				&& WmsSpecialExecutionContext.OUTSOURCE_OUTPUT.equals(stock.getQualitySourceType())
				&& receipt.billDetailId().equals(stock.getQualitySourceId())
				&& ("OUTSOURCE:" + receipt.billDetailId()).equals(stock.getQualityHoldNo());
	}

	/** 合格件须在有效期内实发，已判退的过期原件仍走原件实退。 */
	static boolean expired(Source source, WmsLiveStockEntity stock) {
		return Boolean.TRUE.equals(stock.getExpirationStatus())
				|| source.expiresAt() != null && source.expiresAt().isBefore(LocalDate.now());
	}
}
