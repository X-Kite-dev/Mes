package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mdm.entity.MdmWarehouseLocationEntity;
import com.kitex.mom.mdm.feign.RemoteWarehouseLocationService;
import com.kitex.mom.mdm.feign.RemoteWarehouseService;
import com.kitex.mom.mes.dto.MesWipTransferCommand;
import com.kitex.mom.mes.entity.*;
import com.kitex.mom.mes.enums.ReportModeEnum;
import com.kitex.mom.mes.mapper.*;

import lombok.RequiredArgsConstructor;

import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;

/** 实物发出即从线边库存转入独立在途账，接收才重新形成库存；不改变原工序与报工来源。 */
@Service
@RequiredArgsConstructor
public class MesWipTransferService {
    private final MesActualFactoryAccessService access;
    private final MesWipTransferMapper transfers;
    private final MesWipTransferOperationMapper operations;
    private final MesInventoryQualityCaseMapper qualityCases;
    private final MesWipLossCaseMapper lossCases;
    private final MesWarehouseLiveStockMapper stocks;
    private final MesTaskReportMapper reports;
    private final MesTaskArrangeMapper arranges;
    private final RemoteWarehouseLocationService locations;
    private final RemoteWarehouseService warehouses;
    private final MesWipTransferRequestStore requestStore;
    private final MesWipDispatchTargetService dispatchTargets;
    private final MesWipRedirectEffects redirects;
	private final MesWipSignedReturnService signedReturns;

	/**
	 * 核对当前工厂的精确在制库存并返回发出前的实物及生产目标选择要求。
	 *
	 * @param id 原库存主键
	 * @return 发出预览，包含是否须选择直接后继派工
	 * @throws CheckedException 库存无法核实、在制数量未知或原生规范码不一致
	 */
    public Map<String, Object> source(Long id) {
        String factory = access.require("read");
        require(id != null, "须提供精确库存ID");
        var s =
                stocks.selectOne(
                        stockScope(factory)
                                .eq(MesWarehouseLiveStockEntity::getId, id)
                                .eq(MesWarehouseLiveStockEntity::getMatDetailType, "WIP"));
        require(s != null && s.getNum() != null, "当前工厂在制库存不存在或数量未知");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", String.valueOf(s.getId()));
        result.put("quantity", s.getNum().toPlainString());
        result.put("matCode", s.getMatCode());
        result.put("matName", s.getMatName());
        result.put("matBatch", s.getMatBatch());
        result.put("matUnit", s.getMatUnit());
        result.put("barcode", s.getMatBarcode());
        result.put("physicalLocationCode", s.getPhysicalLocationCode());
        result.put("inspectionStatus", s.getInspectionStatus());
        result.put("stockStatus", s.getStatus());
        result.put("factoryCode", factory);
		// 只预览该件的生产性交接要求，发出时仍锁原生规范码并重新校验目标。
		boolean productionTargetRequired = false;
		if (StrUtil.isNotBlank(s.getMatBarcode()) && Boolean.TRUE.equals(transfers.localSerialOriginInstalled())) {
			String serial = transfers.localSerialOrigin(s.getTenantId(), factory, s.getId());
			require(serial == null || serial.equals(s.getMatBarcode()), "委外衔接单件的当前条码与原生规范码不一致");
			productionTargetRequired = serial != null;
		}
		result.put("productionTargetRequired", productionTargetRequired);
		if (productionTargetRequired) {
			var signedReturn = signedReturns.basis(s.getTenantId(), factory, s.getId(), null);
			if (signedReturn != null) {
				result.put("signedReturnSource", signedReturn);
			}
		}
        return result;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Object page(long current, String status, Long sourceReportId, String matCode) {
        String factory = access.require("read");
        require(current >= 1 && current <= 100000, "页码无效");
        var q =
                scope(factory)
                        .eq(
                                sourceReportId != null,
                                MesWipTransferEntity::getSourceReportId,
                                sourceReportId)
                        .eq(StrUtil.isNotBlank(matCode), MesWipTransferEntity::getMatCode, matCode);
        if ("LOSS_OPEN".equals(status))
            q.exists(
                    "SELECT 1 FROM mes_wip_loss_case c WHERE c.transfer_id=mes_wip_transfer.id AND"
                            + " c.status IN ('PENDING','APPROVED')");
        else if ("LOSS_EXECUTED".equals(status))
            q.gt(MesWipTransferEntity::getLostQuantity, BigDecimal.ZERO);
        else if ("OPEN".equals(status) || "OVERDUE".equals(status))
            q.ne(MesWipTransferEntity::getStatus, "CLOSED");
        else if (StrUtil.isNotBlank(status) && !"ALL".equals(status)) {
            require(Set.of("TRANSIT", "RETURNING", "HOLD", "CLOSED").contains(status), "不支持的转运状态");
            q.eq(MesWipTransferEntity::getStatus, status);
        }
        if ("OVERDUE".equals(status)) q.lt(MesWipTransferEntity::getDueTime, LocalDateTime.now());
        var page =
                transfers.selectPage(
                        new Page<>(current, 30),
                        q.orderByAsc(MesWipTransferEntity::getDueTime)
                                .orderByAsc(MesWipTransferEntity::getId));
        var result =
                new Page<com.kitex.mom.mes.dto.MesWipRedirectActivationDTO.Display>(
                        page.getCurrent(), page.getSize(), page.getTotal());
        result.setRecords(redirects.displays(page.getRecords()));
        return result;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> detail(Long id, long current) {
        String factory = access.require("read");
        require(id != null && current >= 1 && current <= 100000, "单据或页码无效");
        var doc = transfers.selectOne(scope(factory).eq(MesWipTransferEntity::getId, id));
        require(doc != null, "当前工厂转运单不存在");
        var history =
                operations.selectPage(
                        new Page<>(current, 30),
                        new LambdaQueryWrapper<MesWipTransferOperationEntity>()
                                .eq(
                                        MesWipTransferOperationEntity::getTenantId,
                                        TenantContextHolder.getTenantId())
                                .eq(MesWipTransferOperationEntity::getFactoryCode, factory)
                                .eq(MesWipTransferOperationEntity::getTransferId, id)
                                .orderByDesc(MesWipTransferOperationEntity::getId));
		var result = new LinkedHashMap<String, Object>();
		result.put("transfer", redirects.display(doc));
		result.put("operations", history);
		var returnOf = signedReturns.dispatch(doc);
		if (returnOf != null) {
			result.put("signedReturnOf", returnOf.originalTransferId());
		}
		var signedReturn = signedReturns.basis(doc.getTenantId(), factory, null, doc.getId());
		if (signedReturn != null) {
			result.put("signedReturnSource", signedReturn);
		}
		return result;
    }

    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> execute(MesWipTransferCommand c) {
        String factory = access.require("write");
        MesWipTransferCommandCodec.normalize(c);
        var actor = SecurityUtils.getUser();
        String fingerprint = MesWipTransferCommandCodec.fingerprint(c, actor.getId());
        transfers.lockRequest(
                "MES-WIP-TRANSFER:"
                        + TenantContextHolder.getTenantId()
                        + ":"
                        + factory
                        + ":"
                        + c.getRequestId());
        var old =
                operations.selectOne(
                        new LambdaQueryWrapper<MesWipTransferOperationEntity>()
                                .eq(
                                        MesWipTransferOperationEntity::getTenantId,
                                        TenantContextHolder.getTenantId())
                                .eq(MesWipTransferOperationEntity::getFactoryCode, factory)
                                .eq(MesWipTransferOperationEntity::getRequestId, c.getRequestId()));
        if (old != null) {
            require(fingerprint.equals(old.getFingerprint()), "请求号已用于其他内容或操作人，请核对原回执");
            var existing =
                    transfers.selectOne(
                            scope(factory).eq(MesWipTransferEntity::getId, old.getTransferId()));
            require(existing != null, "原回执缺少转运单，请核对数据");
            return Map.of("transfer", existing, "operation", old, "replayed", true);
        }
        requestStore.assertOpen(c, factory);
        MesWipTransferEntity doc;
		MesWipSignedReturnService.Basis signedReturn = null;
        MesWipTransferOperationEntity op = new MesWipTransferOperationEntity();
        op.setTenantId(TenantContextHolder.getTenantId());
        op.setFactoryCode(factory);
        op.setRequestId(c.getRequestId());
        op.setFingerprint(fingerprint);
        op.setOperationType(c.getOperationType());
        op.setOperatorId(actor.getId());
        op.setOperatorCode(actor.getUsername());
        op.setReason(c.getReason());
        op.setQuantity(BigDecimal.ZERO);
        if ("DISPATCH".equals(c.getOperationType())) {
            require(
                    c.getDueTime().isAfter(LocalDateTime.now())
                            && !c.getDueTime().isAfter(LocalDateTime.now().plusDays(30)),
                    "承诺到达须在未来30天内");
            require(
                    c.getTransferId() == null && c.getSourceStockId() != null,
                    "发出须指定精确来源库存，不能指定旧转运单");
            var observed =
                    stocks.selectOne(
                            stockScope(factory)
                                    .eq(MesWarehouseLiveStockEntity::getId, c.getSourceStockId()));
            require(
                    observed != null && observed.getSourceReportId() != null,
                    "转运须有本厂有效原报工库存，不按批次猜测");
			boolean tracked = lockLocalSerial(factory, observed.getId(), observed.getMatBarcode());
            lockReport(observed.getSourceReportId(), factory);
            var source =
                    stocks.selectOne(
                            stockScope(factory)
                                    .eq(MesWarehouseLiveStockEntity::getId, c.getSourceStockId())
                                    .last("FOR UPDATE"));
            require(
                    source != null
                            && Objects.equals(
                                    source.getSourceReportId(), observed.getSourceReportId()),
                    "原库存已变化");
            require(
                    source.getQualityCaseId() == null
                            && "WIP".equals(source.getMatDetailType())
                            && "0".equals(source.getStatus())
                            && Set.of("RELEASED", "NOT_REQUIRED")
                                    .contains(Objects.toString(source.getInspectionStatus(), ""))
                            && StrUtil.isBlank(source.getJudgeStatus()),
                    "仅未锁定、已质量放行且不在退料审批的在制库存可转运");
            require(
                    source.getMatValidEndDate() == null
                            || !source.getMatValidEndDate().isBefore(java.time.LocalDate.now()),
                    "已过期库存不能正常转运接收");
            var report = reports.selectById(source.getSourceReportId());
            require(
                    Objects.equals(report.getMatCode(), source.getMatCode())
                            && Objects.equals(report.getArrangeCode(), source.getBillNo())
                            && Objects.equals(
                                    report.getProduceTaskCode(), source.getProduceTaskCode()),
                    "库存与原报工的物料/派工/工序来源不一致");
            require(
                    source.getNum() != null
                            && source.getNum().signum() > 0
                            && c.getQuantity().compareTo(source.getNum()) <= 0,
                    "发出数量超过实际库存");
            require(
                    c.getExpectedSourceQuantity() != null
                            && source.getNum().compareTo(c.getExpectedSourceQuantity()) == 0,
                    "来源库存数量已变化，请重新核对后发出，不得重复提交旧观察量");
            var arrange =
                    arranges.selectOne(
                            new LambdaQueryWrapper<MesTaskArrangeEntity>()
                                    .eq(
                                            MesTaskArrangeEntity::getTenantId,
                                            TenantContextHolder.getTenantId())
                                    .eq(MesTaskArrangeEntity::getFactoryCode, factory)
                                    .eq(MesTaskArrangeEntity::getCode, source.getBillNo()));
            require(
                    arrange != null
                            && Objects.equals(
                                    arrange.getProduceTaskCode(), source.getProduceTaskCode()),
                    "缺少唯一同厂原派工，无法核验实物标识粒度");
            ReportModeEnum mode =
                    ReportModeEnum.fromCodes(arrange.getReportMode(), arrange.getRouteType());
			if (tracked) {
				require(
						Objects.equals(observed.getMatBarcode(), source.getMatBarcode())
								&& Objects.equals(mode.getCode(), report.getReportMode())
								&& (mode == ReportModeEnum.ONE_CODE
										|| mode == ReportModeEnum.PACKAGE_ONE_CODE)
								&& source.getNum().compareTo(BigDecimal.ONE) == 0,
						"委外衔接单件必须沿原报工方式及规范码整件转运");
				// 同一件仍计在原待装或封箱时，不得同时登记为独立在途件。
				if (mode == ReportModeEnum.PACKAGE_ONE_CODE) {
					require(!transfers.hasActivePackageMembership(
								source.getTenantId(), factory, report.getId(), source.getMatBarcode()),
							"该件仍在原待装清单或包装箱中，请先办理原包装解除再单件发出");
				}
				if (c.getDispatchTarget() == null) {
					signedReturn = signedReturns.basis(source.getTenantId(), factory, source.getId(), null);
					require(signedReturn != null, "须选定原冻结路线的直接后继或从实际签收账发起原路退回");
				}
			}
            if (mode.isIdentifierRequired()) {
                require(
                        StrUtil.isNotBlank(source.getMatBarcode())
                                && c.getQuantity().compareTo(source.getNum()) == 0,
                        "一物一码、流转卡和包装须整件/整卡/整包发出，拆分须先走对应标识业务");
                if (mode == ReportModeEnum.ONE_CODE)
                    require(source.getNum().compareTo(BigDecimal.ONE) == 0, "一物一码库存数量应为1，请治理来源");
                require(
                        stocks.selectCount(
                                        stockScope(factory)
                                                .eq(
                                                        MesWarehouseLiveStockEntity::getMatBarcode,
                                                        source.getMatBarcode())
                                                .gt(
                                                        MesWarehouseLiveStockEntity::getNum,
                                                        BigDecimal.ZERO)
                                                .ne(
                                                        MesWarehouseLiveStockEntity::getId,
                                                        source.getId()))
                                == 0,
                        "同一实物标识存在多个正量库存行，须先核对标识拆分谱系");
                require(
                        transfers.selectCount(
                                        scope(factory)
                                                .eq(
                                                        MesWipTransferEntity::getMatBarcode,
                                                        source.getMatBarcode())
                                                .ne(MesWipTransferEntity::getStatus, "CLOSED"))
                                == 0,
                        "同一实物标识已有未结清转运");
            }
            checkBarcode(source.getMatBarcode(), c.getObservedBarcode());
            require(Boolean.TRUE.equals(c.getConditionConfirmed()), "请确认实物身份、数量和质量条件");
            var from = location(c.getFromLocationCode(), factory);
            var to = location(c.getToLocationCode(), factory);
			if (signedReturn != null) {
				signedReturns.checkLocations(signedReturn, from, to);
			}
			if (tracked) {
				require(
						from.getId() != null && from.getId() > 0,
						"须确认委外衔接单件的原发出库位身份");
			}
            require(!from.getLocationCode().equals(to.getLocationCode()), "来源与目标现场库位不能相同");
            require(
                    StrUtil.isNotBlank(from.getWarehouseCode())
                            && from.getWarehouseCode().equals(to.getWarehouseCode()),
                    "此为同仓现场库位转运；跨仓/跨厂须走WMS调拨，不得改变账务归属");
            require(
                    StrUtil.isBlank(source.getWarehouseCode())
                            || source.getWarehouseCode().equals(from.getWarehouseCode()),
                    "库存已声明仓库与实际来源仓不一致，须走受控跨仓业务");
            require(
                    StrUtil.isBlank(source.getPhysicalLocationCode())
                            || source.getPhysicalLocationCode().equals(from.getLocationCode()),
                    "扫描来源与最近确认的现场库位不一致，请先核对实物");
            var validatedTarget =
                    c.getDispatchTarget() == null ? null : dispatchTargets.validate(c, source, to);
            doc = new MesWipTransferEntity();
            doc.setTenantId(TenantContextHolder.getTenantId());
            doc.setFactoryCode(factory);
            doc.setSourceStockId(source.getId());
            doc.setSourceReportId(source.getSourceReportId());
            doc.setArrangeCode(source.getBillNo());
            doc.setProduceTaskCode(source.getProduceTaskCode());
            doc.setMatCode(source.getMatCode());
            doc.setMatName(source.getMatName());
            doc.setMatBatch(source.getMatBatch());
            doc.setMatBarcode(source.getMatBarcode());
            doc.setMatUnit(source.getMatUnit());
            doc.setReportMode(mode.getCode());
            doc.setIndivisible(mode.isIdentifierRequired());
            doc.setFromLocationCode(from.getLocationCode());
            doc.setFromLocationName(from.getLocationName());
            doc.setToLocationCode(to.getLocationCode());
            doc.setToLocationName(to.getLocationName());
            doc.setQuantity(c.getQuantity());
            doc.setRemainingQuantity(c.getQuantity());
            doc.setReceivedQuantity(BigDecimal.ZERO);
            doc.setReturnedQuantity(BigDecimal.ZERO);
            doc.setQuarantinedQuantity(BigDecimal.ZERO);
            doc.setLostQuantity(BigDecimal.ZERO);
            doc.setStatus("TRANSIT");
            doc.setRevision(1L);
            doc.setDispatchUserId(actor.getId());
            doc.setDispatchTime(LocalDateTime.now());
            doc.setDueTime(c.getDueTime());
            doc.setReason(c.getReason());
            doc.setSourceSnapshot(JSONUtil.toJsonStr(source));
            doc.setLocationSnapshot(JSONUtil.toJsonStr(List.of(from, to)));
            BigDecimal after = source.getNum().subtract(c.getQuantity());
            var u =
                    new LambdaUpdateWrapper<MesWarehouseLiveStockEntity>()
                            .eq(MesWarehouseLiveStockEntity::getId, source.getId())
                            .eq(MesWarehouseLiveStockEntity::getNum, source.getNum())
                            .set(MesWarehouseLiveStockEntity::getNum, after)
                            .set(
                                    MesWarehouseLiveStockEntity::getPhysicalLocationCode,
                                    from.getLocationCode())
                            .set(
                                    MesWarehouseLiveStockEntity::getPhysicalLocationName,
                                    from.getLocationName())
                            .set(
                                    MesWarehouseLiveStockEntity::getPhysicalConfirmedTime,
                                    LocalDateTime.now());
            if (after.signum() == 0) u.set(MesWarehouseLiveStockEntity::getDelFlag, "1");
            require(stocks.update(null, u) == 1, "发出扣减失败，已回滚");
            if (after.signum() > 0)
                require(
                        stocks.selectById(source.getId()).getNum().compareTo(after) == 0,
                        "发出余量发生精度舍入，已回滚");
            require(transfers.insert(doc) == 1, "在途单据保存失败，已回滚");
            op.setBeforeRemaining(BigDecimal.ZERO);
            op.setBeforeStatus("NONE");
            op.setQuantity(c.getQuantity());
            op.setSourceBeforeNum(source.getNum());
            op.setSourceAfterNum(after);
            op.setLocationCode(from.getLocationCode());
            var evidence = new LinkedHashMap<String, Object>();
            evidence.put("source", source);
            evidence.put("locations", List.of(from, to));
            evidence.put("command", c);
            if (validatedTarget != null)
                evidence.put(
                        "dispatchTarget",
                        MesWipTransferCommandCodec.targetEvidence(validatedTarget));
            op.setEvidence(JSONUtil.toJsonStr(evidence));
        } else {
            require(c.getTransferId() != null && c.getSourceStockId() == null, "交接命令须指定转运单，不能另选库存");
			var observed =
                    transfers.selectOne(
                            scope(factory).eq(MesWipTransferEntity::getId, c.getTransferId()));
			require(observed != null, "当前工厂转运单不存在");
			boolean tracked =
					lockLocalSerial(factory, observed.getSourceStockId(), observed.getMatBarcode());
			lockReport(observed.getSourceReportId(), factory);
            doc =
                    transfers.selectOne(
                            scope(factory)
                                    .eq(MesWipTransferEntity::getId, c.getTransferId())
                                    .last("FOR UPDATE"));
            require(doc != null && !"CLOSED".equals(doc.getStatus()), "转运已结清，不得重复交接");
			if (tracked) {
				require(
						Objects.equals(doc.getSourceStockId(), observed.getSourceStockId())
								&& Objects.equals(doc.getSourceReportId(), observed.getSourceReportId())
								&& Objects.equals(doc.getMatBarcode(), observed.getMatBarcode()),
						"委外衔接单件的转运来源已变化，请核对原发出单");
			}
            require(
                    Objects.equals(doc.getRevision(), c.getExpectedRevision()),
                    "转运已被其他命令推进，请刷新核对原回执后操作");
            require(
                    lossCases.selectCount(
                                    new LambdaQueryWrapper<MesWipLossCaseEntity>()
                                            .eq(
                                                    MesWipLossCaseEntity::getTenantId,
                                                    TenantContextHolder.getTenantId())
                                            .eq(MesWipLossCaseEntity::getFactoryCode, factory)
                                            .eq(MesWipLossCaseEntity::getTransferId, doc.getId())
                                            .in(
                                                    MesWipLossCaseEntity::getStatus,
                                                    "PENDING",
                                                    "APPROVED"))
                            == 0,
                    "存在待审批/待执行丢失核销，须先完成、驳回或撤回，不能并行改变在途事实");
            op.setBeforeRemaining(doc.getRemainingQuantity());
            op.setBeforeStatus(doc.getStatus());
            var beforeEvidence = new LinkedHashMap<String, Object>();
            beforeEvidence.put("before", doc);
            beforeEvidence.put("command", c);
            var redirect = redirects.resolve(doc);
            if (redirect != null) beforeEvidence.put("redirectActivation", redirect);
            op.setEvidence(JSONUtil.toJsonStr(beforeEvidence));
            switch (c.getOperationType()) {
                case "RECEIVE", "RECEIVE_RETURN", "RECEIVE_QUARANTINE" -> {
                    boolean quarantine = "RECEIVE_QUARANTINE".equals(c.getOperationType());
                    boolean returning =
                            "RECEIVE_RETURN".equals(c.getOperationType())
                                    || quarantine && "RETURNING".equals(doc.getResumeStatus());
                    require(
                            (quarantine ? "HOLD" : returning ? "RETURNING" : "TRANSIT")
                                    .equals(doc.getStatus()),
                            "当前状态不允许该接收；异常实收须先暂停在途");
                    if (quarantine)
                        require(
                                Set.of("TRANSIT", "RETURNING")
                                        .contains(Objects.toString(doc.getResumeStatus(), "")),
                                "异常在途方向不可核验");
                    require(
                            !Objects.equals(
                                    actor.getId(),
                                    returning ? doc.getReturnUserId() : doc.getDispatchUserId()),
                            "接收人与本次发出/退回申请人必须不同");
                    require(
                            c.getQuantity().compareTo(doc.getRemainingQuantity()) <= 0,
                            "接收量超过剩余在途数量；溢收不得自动增库存");
                    require(
                            !Boolean.TRUE.equals(doc.getIndivisible())
                                    || c.getQuantity().compareTo(doc.getRemainingQuantity()) == 0,
                            "整件/整卡/整包转运须完整接收，不能在交接时伪造子标识");
                    require(
                            quarantine
                                    ? Boolean.TRUE.equals(c.getSegregationConfirmed())
                                    : Boolean.TRUE.equals(c.getConditionConfirmed()),
                            "须确认实际身份、数量及相应现场条件；异常件须已实收并隔离标识");
                    checkBarcode(doc.getMatBarcode(), c.getObservedBarcode());
                    String target = redirects.receivingTarget(doc, returning);
                    require(target.equals(c.getScannedLocationCode()), "扫描库位与本次接收目标不一致");
                    var loc = location(target, factory);
					if (tracked) {
						require(
								returning || redirect == null,
								"委外衔接单件的接收目标已改向，请按原发出办理退回");
						verifyTrackedReceiptLocation(doc, loc, returning);
					}
                    if (!returning && redirect != null)
                        require(
                                Objects.equals(
                                        loc.getId() == null ? null : loc.getId().toString(),
                                        redirect.check().reference().point().id()),
                                "生效接收位置身份已变化，不能用同编码的新库位代替原位置");
                    require(
                            Objects.equals(
                                    loc.getWarehouseCode(),
                                    JSONUtil.parseArray(doc.getLocationSnapshot())
                                            .getJSONObject(0)
                                            .getStr("warehouseCode")),
                            "现场库位所属仓库已变化，不能借转运跨仓恢复库存");
                    var frozen =
                            JSONUtil.toBean(
                                    doc.getSourceSnapshot(), MesWarehouseLiveStockEntity.class);
                    require(
                            quarantine
                                    || frozen.getMatValidEndDate() == null
                                    || !frozen.getMatValidEndDate()
                                            .isBefore(java.time.LocalDate.now()),
                            "在途已过期，须进入质量异常处置，不能直接恢复可用库存");
                    var result = new MesWarehouseLiveStockEntity();
                    BeanUtils.copyProperties(
                            frozen,
                            result,
                            "id",
                            "createBy",
                            "createTime",
                            "updateBy",
                            "updateTime",
                            "delFlag");
                    result.setNum(c.getQuantity());
                    result.setTenantId(TenantContextHolder.getTenantId());
                    result.setFactoryCode(factory);
                    result.setPhysicalLocationCode(loc.getLocationCode());
                    result.setPhysicalLocationName(loc.getLocationName());
                    result.setPhysicalConfirmedTime(LocalDateTime.now());
                    if (quarantine) {
						result.setQualityCaseId(IdUtil.getSnowflakeNextId());
                        result.setStatus("1");
                        result.setInspectionStatus("PENDING");
                        result.setJudgeStatus(null);
                        result.setQualityDispositionReceiptId(null);
                        result.setQualityOriginCaseId(null);
                        result.setQualityReleaseReceiptId(null);
                    }
					if (tracked) {
						// 先确定原生库存、操作的完整身份，提交时核同一事务的实际接收效果。
						result.setId(IdUtil.getSnowflakeNextId());
						op.setId(IdUtil.getSnowflakeNextId());
						require(
								Boolean.TRUE.equals(transfers.prepareLocalSerialReceive(
										doc.getTenantId(),
										factory,
										doc.getId(),
										result.getId(),
										op.getId(),
										c.getOperationType())),
								"委外衔接单件的原发出、实收库存或接收原件无法核对");
					}
                    require(stocks.insert(result) == 1, "实收库存保存失败，已回滚");
                    var saved = stocks.selectById(result.getId());
                    require(
                            saved != null && saved.getNum().compareTo(c.getQuantity()) == 0,
                            "接收数量精度不一致，已回滚");
                    doc.setRemainingQuantity(doc.getRemainingQuantity().subtract(c.getQuantity()));
                    if (quarantine)
                        doc.setQuarantinedQuantity(
                                doc.getQuarantinedQuantity().add(c.getQuantity()));
                    else if (returning)
                        doc.setReturnedQuantity(doc.getReturnedQuantity().add(c.getQuantity()));
                    else doc.setReceivedQuantity(doc.getReceivedQuantity().add(c.getQuantity()));
                    if (doc.getRemainingQuantity().signum() == 0) {
                        doc.setStatus("CLOSED");
                        doc.setClosedTime(LocalDateTime.now());
                    }
                    op.setResultStockId(result.getId());
                    op.setQuantity(c.getQuantity());
                    op.setLocationCode(target);
                    op.setEvidence(
                            JSONUtil.toJsonStr(
                                    Map.of(
                                            "before",
                                            op.getEvidence(),
                                            "location",
                                            loc,
                                            "result",
                                            saved)));
                    if (quarantine) {
						if (op.getId() == null) {
							op.setId(IdUtil.getSnowflakeNextId());
						}
                        op.setQualityCaseId(result.getQualityCaseId());
                        var incident = new MesInventoryQualityCaseEntity();
                        incident.setId(result.getQualityCaseId());
                        incident.setTenantId(TenantContextHolder.getTenantId());
                        incident.setFactoryCode(factory);
                        incident.setTransferId(doc.getId());
                        incident.setReceiptId(op.getId());
                        incident.setSourceReportId(doc.getSourceReportId());
                        incident.setSourceStockId(doc.getSourceStockId());
                        incident.setStockId(result.getId());
                        incident.setQuantity(c.getQuantity());
                        incident.setMatCode(doc.getMatCode());
                        incident.setMatName(doc.getMatName());
                        incident.setMatBatch(doc.getMatBatch());
                        incident.setMatBarcode(doc.getMatBarcode());
                        incident.setMatUnit(doc.getMatUnit());
                        incident.setLocationCode(target);
                        incident.setLocationName(loc.getLocationName());
                        incident.setExceptionType(c.getExceptionType());
                        incident.setReason(c.getReason());
                        incident.setSegregationEvidence(c.getSegregationEvidence());
                        incident.setReceiverId(actor.getId());
                        incident.setReceiverCode(actor.getUsername());
                        incident.setSourceSnapshot(doc.getSourceSnapshot());
                        require(qualityCases.insert(incident) == 1, "独立质量案件保存失败，已回滚");
                    }
                }
                case "REQUEST_RETURN" -> {
                    require(
                            "TRANSIT".equals(doc.getStatus())
                                    || "HOLD".equals(doc.getStatus())
                                            && "TRANSIT".equals(doc.getResumeStatus()),
                            "当前不能再次申请退回");
                    doc.setStatus("RETURNING");
                    doc.setReturnUserId(actor.getId());
                }
                case "HOLD" -> {
                    require(
                            Set.of("TRANSIT", "RETURNING").contains(doc.getStatus()),
                            "当前不能重复登记在途阻断");
                    doc.setResumeStatus(doc.getStatus());
                    doc.setStatus("HOLD");
                    doc.setHoldUserId(actor.getId());
                }
                case "RESUME" -> {
                    require(
                            "HOLD".equals(doc.getStatus())
                                    && Set.of("TRANSIT", "RETURNING")
                                            .contains(Objects.toString(doc.getResumeStatus(), "")),
                            "当前无可解除的在途阻断");
                    require(!Objects.equals(doc.getHoldUserId(), actor.getId()), "异常解除须由另一名授权人员复核");
                    require(
                            Boolean.TRUE.equals(c.getConditionConfirmed()),
                            "异常未消除或质量条件已改变，不得恢复正常交接");
                    doc.setStatus(doc.getResumeStatus());
                }
                default -> throw new CheckedException("不支持的在制转运操作");
            }
            doc.setRevision(doc.getRevision() + 1);
            require(transfers.updateById(doc) == 1, "转运状态保存失败，已回滚");
        }
        op.setTransferId(doc.getId());
        op.setSequenceNo(doc.getRevision());
        op.setAfterRemaining(doc.getRemainingQuantity());
        op.setAfterStatus(doc.getStatus());
        require(operations.insert(op) == 1, "转运永久回执保存失败，已回滚");
		if (signedReturn != null) {
			signedReturns.register(doc, signedReturn);
		}
        return Map.of("transfer", doc, "operation", op, "replayed", false);
    }

	/** 已追踪单件先锁规范码，再锁原报工及库存或转运单，和原件耗用、归还使用同一把锁。 */
	private boolean lockLocalSerial(String factory, Long stockId, String barcode) {
		if (StrUtil.isBlank(barcode) || !Boolean.TRUE.equals(transfers.localSerialOriginInstalled())) {
			return false;
		}
		Long tenant = TenantContextHolder.getTenantId();
		String serial = transfers.localSerialOrigin(tenant, factory, stockId);
		if (serial == null) {
			return false;
		}
		require(serial.equals(barcode), "委外衔接单件的当前条码与原生规范码不一致");
		transfers.lockLocalSerial(tenant, factory, serial);
		return true;
	}

	/** 实收按原发出工序目标的库位主键核对，退回按原发出库位主键核对。 */
	private void verifyTrackedReceiptLocation(
			MesWipTransferEntity doc, MdmWarehouseLocationEntity location, boolean returning) {
		var originals = operations.selectList(
				new LambdaQueryWrapper<MesWipTransferOperationEntity>()
						.eq(MesWipTransferOperationEntity::getTenantId, doc.getTenantId())
						.eq(MesWipTransferOperationEntity::getFactoryCode, doc.getFactoryCode())
						.eq(MesWipTransferOperationEntity::getTransferId, doc.getId())
						.eq(MesWipTransferOperationEntity::getSequenceNo, 1L)
						.last("LIMIT 2"));
		String expectedId;
		if (returning) {
			MesWipTransferOriginVerifier.verify(doc, originals);
			expectedId = JSONUtil.parseArray(doc.getLocationSnapshot()).getJSONObject(0).getStr("id");
		} else {
			var signedReturn = signedReturns.dispatch(doc);
			if (signedReturn != null) {
				MesWipTransferOriginVerifier.verify(doc, originals);
				expectedId = signedReturn.toLocationId();
			}
			else {
				var target = MesWipDeliveryBoundOrigin.freeze(doc, originals);
				require(target != null, "委外衔接单件缺少实际发出时冻结的后继工位和接收位置");
				expectedId = target.reference().point().id();
			}
		}
		require(
				location.getId() != null
						&& location.getId() > 0
						&& location.getId().toString().equals(expectedId),
				"扫描库位身份与原交接依据不一致，请核对原库位");
	}

    private MdmWarehouseLocationEntity location(String code, String factory) {
        require(StrUtil.isNotBlank(code), "须扫描或填写实际现场库位编码");
        var response = locations.getByCode(code);
        var value = response == null ? null : response.getData();
        require(
                response != null
                        && response.isOk()
                        && value != null
                        && code.equals(value.getLocationCode())
                        && factory.equals(value.getFactoryCode())
                        && Objects.equals(value.getTenantId(), TenantContextHolder.getTenantId())
                        && Boolean.TRUE.equals(value.getStatus())
                        && Integer.valueOf(3).equals(value.getLocationLevel()),
                "MDM无法证明该库位为本厂已启用的实际库位");
        var warehouse = warehouses.getByCode(value.getWarehouseCode());
        require(
                warehouse != null
                        && warehouse.isOk()
                        && warehouse.getData() != null
                        && Objects.equals(
                                value.getWarehouseCode(), warehouse.getData().getWarehouseCode())
                        && factory.equals(warehouse.getData().getFactoryCode())
                        && Objects.equals(
                                TenantContextHolder.getTenantId(),
                                warehouse.getData().getTenantId())
                        && Boolean.TRUE.equals(warehouse.getData().getStatus()),
                "现场库位所属仓库未启用或归属不可核验");
        return value;
    }

    private void lockReport(Long id, String factory) {
        var r =
                reports.selectOne(
                        new LambdaQueryWrapper<MesTaskReportEntity>()
                                .eq(MesTaskReportEntity::getId, id)
                                .eq(MesTaskReportEntity::getFactoryCode, factory)
                                .eq(
                                        MesTaskReportEntity::getTenantId,
                                        TenantContextHolder.getTenantId())
                                .last("FOR UPDATE"));
        require(r != null && "EFFECTIVE".equals(r.getStatus()), "转运原报工不存在或已失效，禁止猜测恢复库存");
    }

    private void checkBarcode(String expected, String observed) {
        require(
                Objects.equals(
                        StrUtil.blankToDefault(expected, ""), StrUtil.blankToDefault(observed, "")),
                "实物条码与原库存不一致");
    }

    private LambdaQueryWrapper<MesWipTransferEntity> scope(String factory) {
        return new LambdaQueryWrapper<MesWipTransferEntity>()
                .eq(MesWipTransferEntity::getTenantId, TenantContextHolder.getTenantId())
                .eq(MesWipTransferEntity::getFactoryCode, factory);
    }

    private LambdaQueryWrapper<MesWarehouseLiveStockEntity> stockScope(String factory) {
        return new LambdaQueryWrapper<MesWarehouseLiveStockEntity>()
                .eq(MesWarehouseLiveStockEntity::getTenantId, TenantContextHolder.getTenantId())
                .eq(MesWarehouseLiveStockEntity::getFactoryCode, factory);
    }

    private void require(boolean ok, String message) {
        if (!ok) throw new CheckedException(message);
    }
}
