package com.kitex.mom.wms.service.special;

import com.kitex.mom.wms.entity.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.*;
import java.util.function.Supplier;

import static com.kitex.mom.wms.service.special.WmsSpecialRules.*;

/**
 * 特殊来源只能由已锁定申请的专用事务生成；不跨线程传播。
 */
public final class WmsSpecialExecutionContext {
	public static final String DOCUMENT = "wms_special_order";
	static final String OUTSOURCE_OUTPUT = "WMS_OUTSOURCE_OUTPUT";

	private record Bound(Long order, String type, Map<Object, WmsInoutFlowEntity> sources, boolean quarantine,
			boolean outsourceInspection) {
	}

	private static final ThreadLocal<Bound> CURRENT = new ThreadLocal<>();

	private WmsSpecialExecutionContext() {
	}

	static <T> T execute(Long order, String type, Map<Object, WmsInoutFlowEntity> sources, Supplier<T> work) {
		return execute(order, type, sources, false, work);
	}

	static <T> T execute(Long order, String type, Map<Object, WmsInoutFlowEntity> sources, boolean quarantine,
	                     Supplier<T> work) {
		return execute(order, type, sources, quarantine, false, work);
	}

	/**
	 * 冻结原件收回规则和正式委外回货的必检标志，仅允许在本次原仓入账事务使用。
	 * 两种来源各自使用独立的身份和质量凭据。
	 */
	static <T> T execute(Long order, String type, Map<Object, WmsInoutFlowEntity> sources, boolean quarantine,
	                     boolean outsourceInspection, Supplier<T> work) {
		require(CURRENT.get() == null && order != null &&
						TransactionSynchronizationManager.isActualTransactionActive(),
				"特殊收发须在已锁定原申请的统一事务内记账");
		var frozen = new IdentityHashMap<Object, WmsInoutFlowEntity>();
		frozen.putAll(sources);
		CURRENT.set(new Bound(order, type, frozen, quarantine, outsourceInspection));
		try {
			return work.get();
		} finally {
			CURRENT.remove();
		}
	}

	public static void check(String type, Long order, String document) {
		var context = CURRENT.get();
		if (context == null && !DOCUMENT.equals(document)) {
			return;
		}
		require(context != null && DOCUMENT.equals(document) && Objects.equals(order, context.order()) &&
						Objects.equals(type, context.type()) &&
						TransactionSynchronizationManager.isActualTransactionActive(),
				"特殊收发请从原申请办理，不能通过普通收发入口指定来源");
	}

	private static WmsInoutFlowEntity source(Object detail) {
		var context = CURRENT.get();
		return context == null ? null : context.sources().get(detail);
	}

	/**
	 * 返回受控事务按明细对象绑定的原发出流水，供入库重复校验区分不同原件。
	 * 普通收货和未绑定明细返回空值；请求字段或expansion不能提供该来源证明。
	 *
	 * @param detail 本次实际收回入库明细，必须是专用编排已绑定的同一对象
	 * @return 真实原流水主键；普通入库或正向特殊收货为空
	 */
	public static Long inboundSourceFlowId(WmsInBillDetailEntity detail) {
		var source = source(detail);
		if (source == null) {
			return null;
		}
		require(TransactionSynchronizationManager.isActualTransactionActive() &&
				source.getId() != null && source.getId() > 0, "原件收回的受控事务或原流水身份无效");
		return source.getId();
	}

	/** 原仓库存出生时保存质量标识，正式委外加工品始终按实际入库明细隔离。 */
	public static void restoreInbound(WmsInBillDetailEntity detail, WmsLiveStockEntity stock) {
		var source = source(detail);
		var context = CURRENT.get();
		if (context != null && context.outsourceInspection()) {
			require(source == null && detail.getId() != null && detail.getId() > 0
							&& Objects.equals(detail.getId(), stock.getSourceInBillDetailId()),
					"委外加工品须按本次实际入库明细登记隔离");
			stock.setStatus(1);
			stock.setQualityStatus("ISOLATED");
			stock.setQualityResult(null);
			stock.setIsQualityTest("1");
			stock.setQualityHoldNo("OUTSOURCE:" + detail.getId());
			stock.setQualitySourceType(OUTSOURCE_OUTPUT);
			stock.setQualitySourceId(detail.getId().toString());
			return;
		}
		if (source == null) {
			return;
		}
		require(source.getStockInTime() != null, "原出库流水缺少首次入库时间，不能重建退回库存");
		require(Boolean.TRUE.equals(source.getSerialManaged()) == Boolean.TRUE.equals(stock.getSerialManaged()),
				"当前标识规则与原实物单件属性不一致，请核对原件");
		WmsSpecialStockProof.copySource(source, stock);
		stock.setInTime(source.getStockInTime());
		if (context.quarantine()) {
			stock.setStatus(1);
			stock.setQualityStatus("ISOLATED");
			stock.setQualityResult(null);
			stock.setIsQualityTest("1");
			stock.setQualityHoldNo("SPECIAL-RETURN:" + CURRENT.get().order());
			stock.setQualitySourceType("WMS_SPECIAL_RETURN");
			stock.setQualitySourceId(CURRENT.get().order().toString());
		}
	}

	/** 同事务冻结初次入库流水的质量来源，供后续质检资格和原件守恒核验。 */
	public static void restoreInboundFlow(WmsInBillDetailEntity detail, WmsInoutFlowEntity flow,
	                                      WmsLiveStockEntity stock) {
		flow.setStockInTime(stock.getInTime());
		var context = CURRENT.get();
		if (context != null && context.outsourceInspection()) {
			require(OUTSOURCE_OUTPUT.equals(stock.getQualitySourceType()), "委外回货缺少原隔离库存");
			WmsSpecialStockProof.copyFirstSource(stock, flow);
			// 加工品仍产生原生首次入库凭据，按专用隔离来源识别其质量范围。
			flow.setStockProofType("INBOUND");
			return;
		}
		var source = source(detail);
		if (source == null) {
			return;
		}
		WmsSpecialStockProof.copyFirstSource(stock, flow);
		flow.setSourceFlowId(source.getId());
		flow.setStockProofType("SPECIAL_RETURN");
	}

	public static void markOutboundFlow(WmsOutBillDetailEntity detail, WmsInoutFlowEntity flow) {
		var source = source(detail);
		if (source != null) {
			flow.setSourceFlowId(source.getId());
			flow.setStockProofType("SPECIAL_RETURN");
		}
	}
}
