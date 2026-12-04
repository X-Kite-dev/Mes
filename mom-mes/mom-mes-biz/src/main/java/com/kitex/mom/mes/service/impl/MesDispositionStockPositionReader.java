package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.dto.MesDispositionStockPosition;
import com.kitex.mom.mes.dto.MesReportReverseRequestDTO.PackingBalance;
import com.kitex.mom.mes.entity.MesQualityStockProofEntity;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.entity.MesWarehouseLiveStockEntity;
import com.kitex.mom.mes.entity.MesWipTransferEntity;
import com.kitex.mom.mes.mapper.MesQualityStockProofMapper;
import com.kitex.mom.mes.mapper.MesTaskArrangeMapper;
import com.kitex.mom.mes.mapper.MesTaskMapper;
import com.kitex.mom.mes.mapper.MesTaskReportMapper;
import com.kitex.mom.mes.mapper.MesWarehouseLiveStockMapper;
import com.kitex.mom.mes.mapper.MesWipTransferMapper;
import com.kitex.mom.mes.mapper.MesWrapRecordMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Objects;

/** 核对所选处置的原凭证和当前库存、封箱、成品入库及在制转运。办理执行时须在根锁内重新取证。 */
@Service
@RequiredArgsConstructor
public class MesDispositionStockPositionReader {
	private final MesDispositionReturnStockReader sources;
	private final MesPackagingInboundGuard inboundGuard;
	private final MesTaskMapper tasks;
	private final MesTaskReportMapper reports;
	private final MesTaskArrangeMapper arrangements;
	private final MesQualityStockProofMapper proofs;
	private final MesWarehouseLiveStockMapper stocks;
	private final MesWrapRecordMapper wraps;
	private final MesWipTransferMapper transfers;

	/** 用原任务、处置事件、回执和转换凭证四者定位，避免凭库存号跨报工查看无关实物。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public MesDispositionStockPosition read(Long inspection, Long event, String receipt, long proofId) {
		if (proofId <= 0) {
			throw new CheckedException("请选择真实库存转换凭证");
		}
		var page = sources.read(inspection, event, receipt, proofId - 1);
		if (page.reason() != null || page.items().isEmpty()
				|| !Long.toString(proofId).equals(page.items().get(0).proofId())) {
			throw new CheckedException("该凭证未归入所选放行处置");
		}
		var item = page.items().get(0);
		Long tenant = Long.valueOf(page.tenantId());
		String factory = page.factoryCode();
		var proof = proofs.selectOne(new LambdaQueryWrapper<MesQualityStockProofEntity>()
				.eq(MesQualityStockProofEntity::getTenantId, tenant)
				.eq(MesQualityStockProofEntity::getFactoryCode, factory).eq(MesQualityStockProofEntity::getId, proofId));
		if (proof == null) {
			throw new CheckedException("当前工厂原转换凭证不可见");
		}
		var report = reports.selectOne(new LambdaQueryWrapper<MesTaskReportEntity>()
				.eq(MesTaskReportEntity::getTenantId, tenant).eq(MesTaskReportEntity::getFactoryCode, factory)
				.eq(MesTaskReportEntity::getId, proof.getSourceReportId())
				.eq(MesTaskReportEntity::getProduceTaskCode, proof.getProduceTaskCode()));
		if (report == null) {
			throw new CheckedException("当前工厂缺少凭证对应的原报工");
		}
		var stock = stocks.selectOne(new LambdaQueryWrapper<MesWarehouseLiveStockEntity>()
				.select(MesWarehouseLiveStockEntity::getId, MesWarehouseLiveStockEntity::getNum, MesWarehouseLiveStockEntity::getStatus,
						MesWarehouseLiveStockEntity::getInspectionStatus, MesWarehouseLiveStockEntity::getDispositionHoldId,
						MesWarehouseLiveStockEntity::getMatCode, MesWarehouseLiveStockEntity::getMatUnit,
						MesWarehouseLiveStockEntity::getMatBatch, MesWarehouseLiveStockEntity::getMatBarcode)
				.eq(MesWarehouseLiveStockEntity::getTenantId, tenant)
				.eq(MesWarehouseLiveStockEntity::getFactoryCode, factory)
				.eq(MesWarehouseLiveStockEntity::getId, proof.getResultStockId())
				.eq(MesWarehouseLiveStockEntity::getSourceReportId, report.getId()));
		if (stock != null && (!Objects.equals(stock.getMatCode(), proof.getMatCode())
				|| !Objects.equals(stock.getMatUnit(), proof.getMatUnit())
				|| !Objects.equals(stock.getMatBatch(), proof.getMatBatch())
				|| !Objects.equals(stock.getMatBarcode(), proof.getMatBarcode()))) {
			stock = null;
		}
		var balance = MesReportOutputBalance.read(report);
		boolean sameUnit = item.unit().equals(report.getReportUnit());
		String inbound = null;
		String inboundGap = null;
		PackingBalance packaging = null;
		String packagingGap = null;
		if (sameUnit) {
			try {
				var owners = tasks.selectList(new LambdaQueryWrapper<MesTaskEntity>()
						.eq(MesTaskEntity::getTenantId, tenant).eq(MesTaskEntity::getFactoryCode, factory)
						.eq(MesTaskEntity::getCode, report.getTaskCode()).last("LIMIT 2"));
				if (owners.size() != 1) {
					throw new CheckedException("原工单未唯一归属本厂");
				}
				inbound = number(inboundGuard.verifiedAllocations(owners.get(0)).getOrDefault(report.getId(), BigDecimal.ZERO));
			} catch (CheckedException unconfirmed) {
				inboundGap = unconfirmed.getMessage();
			}
			try {
				packaging = packaging(report, balance);
			} catch (IllegalArgumentException | CheckedException unknown) {
				packagingGap = unknown.getMessage();
			}
		} else {
			inboundGap = "报工单位与原转换单位不一致";
			packagingGap = inboundGap;
		}
		long open = transfers.selectCount(new LambdaQueryWrapper<MesWipTransferEntity>()
				.eq(MesWipTransferEntity::getTenantId, tenant).eq(MesWipTransferEntity::getFactoryCode, factory)
				.eq(MesWipTransferEntity::getSourceReportId, report.getId())
				.and(w -> w.isNull(MesWipTransferEntity::getStatus).or().ne(MesWipTransferEntity::getStatus, "CLOSED")
						.or().gt(MesWipTransferEntity::getLostQuantity, BigDecimal.ZERO)));
		return new MesDispositionStockPosition(page.tenantId(), factory, page.actorId(), page.inspectionId(), page.eventId(),
				receipt, item.proofId(),
				item.reportId(), item.stockId(), stock == null ? null : number(stock.getNum()),
				stock == null ? null : stock.getInspectionStatus(), locked(stock), sameUnit ? number(balance.released()) : null,
				inbound, inboundGap, packaging, packagingGap, open, item.unit());
	}

	/** 按原派工和原报工的有效数量核对箱内、待封、拆出的余额，保留缺少原件的原因。 */
	private PackingBalance packaging(MesTaskReportEntity report, MesReportOutputBalance balance) {
		var owners = arrangements.selectList(new LambdaQueryWrapper<MesTaskArrangeEntity>()
				.eq(MesTaskArrangeEntity::getTenantId, report.getTenantId())
				.eq(MesTaskArrangeEntity::getFactoryCode, report.getFactoryCode())
				.eq(MesTaskArrangeEntity::getTaskCode, report.getTaskCode())
				.eq(MesTaskArrangeEntity::getProduceTaskCode, report.getProduceTaskCode())
				.eq(MesTaskArrangeEntity::getCode, report.getArrangeCode()).last("LIMIT 2"));
		if (owners.size() != 1) {
			throw new CheckedException("包装来源派工不唯一");
		}
		var mode = MesReportPackagingCorrection.mode(report, owners.get(0));
		var contents = wraps.selectList(MesReportPackagingCorrection.contents(report).last("LIMIT 1001"));
		return MesReportPackagingCorrection.currentPacking(report, contents, mode, number(balance.effective()));
	}

	private static Boolean locked(MesWarehouseLiveStockEntity stock) {
		if (stock == null) {
			return null;
		}
		if (stock.getDispositionHoldId() != null) {
			return true;
		}
		return switch (Objects.toString(stock.getStatus(), "")) {
			case "0" -> false;
			case "1" -> true;
			default -> null;
		};
	}

	private static String number(BigDecimal quantity) {
		return quantity == null ? null : quantity.stripTrailingZeros().toPlainString();
	}
}
