package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.IdUtil;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mdm.feign.RemoteFactoryModelService;
import com.kitex.mom.mes.dto.MesOutsourceCustodyDTO.Accepted;
import com.kitex.mom.mes.dto.MesOutsourceCustodyDTO.Receive;
import com.kitex.mom.mes.dto.MesOutsourceCustodyDTO.Row;
import com.kitex.mom.mes.dto.MesOutsourceCustodyDTO.Site;
import com.kitex.mom.mes.dto.MesWarehouseLiveStockInoutDTO;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import com.kitex.mom.mes.entity.MesWarehouseInoutEntity;
import com.kitex.mom.mes.enums.InOutEnum;
import com.kitex.mom.mes.enums.MesWarehouseMatDetailTypeEnum;
import com.kitex.mom.mes.enums.WarehouseInBizTypeEnum;
import com.kitex.mom.mes.mapper.MesOutsourceCustodyLedger;
import com.kitex.mom.mes.mapper.MesOutsourceCustodyLedger.Entry;
import com.kitex.mom.mes.mapper.MesProduceTaskMapper;
import com.kitex.mom.mes.mapper.MesWarehouseInoutMapper;
import com.kitex.mom.mes.service.MesWarehouseLiveStockService;
import com.kitex.mom.wms.api.feign.RemoteWmsOutsourceMove;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.Source;
import com.kitex.mom.wms.dto.WmsOutsourceMoveDTO.Proof;
import com.kitex.mom.wms.dto.WmsSpecialMovementQuantity;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/** WMS 已发回的合格原件由车间实际签收，在线边形成原工序的受控在制品。 */
@Service
@RequiredArgsConstructor
public class MesOutsourceCustodyService {

	private static final String HANDOVER = "MES_HANDOVER";
	private static final String TYPE = WarehouseInBizTypeEnum.OUTSOURCE_HANDOVER.getCode();

	private final MesActualFactoryAccessService access;
	private final MesOutsourceOriginService origins;
	private final RemoteWmsOutsourceMove wms;
	private final RemoteFactoryModelService factoryModel;
	private final MesProduceTaskMapper operations;
	private final MesProductionTaskMutex taskMutex;
	private final MesOutsourceCustodyLedger ledger;
	private final MesWarehouseLiveStockService stock;
	private final MesWarehouseInoutMapper flows;
	private final MesPhysicalTransformCodec codec;

	/** 原仓在实发事务前核委外工序仍可签收，返回真实原任务的冻结身份。 */
	public Source authorizeDispatch(String operationId, String warehouseCode) {
		var source = origins.authorizeCustody(operationId, warehouseCode);
		ledger.requireReady();
		return source;
	}

	/**
	 * @param operationCode 当前实际工序任务号
	 * @return 正向原实发及 MES 实际签收状态，签收空值表示在途
	 */
	public List<Row> movements(String operationCode) {
		var source = origin(operationCode).source();
		ledger.requireReady();
		List<Proof> posted = data(wms.list(source.operationId()), "仓库实发凭证暂时无法核验，请按原工序重查");
		Map<String, Entry> accepted = ledger.byOperation(source).stream()
				.collect(Collectors.toMap(entry -> entry.accepted().moveId(), entry -> entry));
		var result = new ArrayList<Row>();
		var seen = new HashSet<String>();
		for (var proof : posted) {
			verify(source, proof);
			require(seen.add(proof.moveId()), "同一原实发返回了重复凭证");
			if (HANDOVER.equals(proof.kind())) {
				var existing = accepted.remove(proof.moveId());
				if (existing != null) {
					require(existing.accepted().unit().equals(proof.unit())
									&& quantity(existing.accepted().quantity()).compareTo(quantity(proof.quantity())) == 0,
							"原签收数量或单位与仓库实发不一致");
				}
				result.add(new Row(proof, existing == null ? null : existing.accepted()));
			}
		}
		require(accepted.isEmpty(), "原签收关联的仓库实发凭证暂未核定");
		return List.copyOf(result);
	}

	/**
	 * @param operationCode 当前实际工序任务号
	 * @return 真实当前工厂且与冻结工位设置一致的签收工位
	 */
	public List<Site> sites(String operationCode) {
		var origin = origin(operationCode);
		require(origin.active(), "原委外工序当前不能签收");
		ledger.requireReady();
		return eligibleSites(origin.source(), operation(origin.source()));
	}

	/**
	 * 原号同文重投返回同一签收，实物库存、实际入库证据和本地回执一同提交。
	 *
	 * @param command 实发原件、接收工位和现场扫描
	 * @return 实际产出的原签收凭证
	 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public Accepted receive(Receive command) {
		require(command != null, "请选择实际委外回货和接收工位");
		String factory = access.require("write");
		String receiver = codec.code(SecurityUtils.getUser().getUsername(), "实际签收账号", 100);
		codec.code(command.requestId(), "签收请求号", 100);
		codec.code(command.siteCode(), "接收工位", 100);
		codec.code(command.scannedCode(), "实际到货标识", 200);
		long moveId = codec.id(command.moveId());
		var origin = origin(command.operationCode());
		var source = origin.source();
		require(factory.equals(source.factoryCode()), "当前工厂与原委外工序不一致");
		ledger.requireReady();
		ledger.lockRequest(codec.id(source.tenantId()), command.requestId());
		var saved = ledger.byRequest(source, command.requestId());
		if (saved != null) {
			return readOriginal(saved, source, command, receiver);
		}
		require(origin.active(), "原工序已结束或原工单未下达，当前不能签收");

		// 先取只读仓库实发证据，再取原 MES 工单锁。WMS 实发预检也会查询本域原任务。
		var proof = data(wms.proof(command.moveId()), "仓库实发原件暂时无法核验，请按原号重试");
		var amount = verify(source, proof);
		require(HANDOVER.equals(proof.kind()) && command.moveId().equals(proof.moveId()), "请选择原工序的实际合格品发回");
		String expectedScan = proof.barcode() == null || proof.barcode().isEmpty() ? proof.outBillNo() : proof.barcode();
		require(command.scannedCode().equals(expectedScan), "现场标识与本次发回原件不一致");
		var expiresAt = date(proof.expiresAt());
		require(expiresAt == null || !expiresAt.isBefore(LocalDate.now()), "实物已超过有效期，请核对原单和质量处置");

		taskMutex.lock(source.taskCode());
		var locked = origin(command.operationCode());
		require(locked.active() && source.equals(locked.source()), "原工单或工序已变化，请刷新后按原号重核");
		require(ledger.byMove(source, moveId) == null, "该笔实发原件已有原签收，请核对已有回执");
		var actual = operation(source);
		var candidates = eligibleSites(source, actual).stream().filter(site -> site.code().equals(command.siteCode())).toList();
		require(candidates.size() == 1, "所选接收工位已停用、归属不一致或超出原工序设置");
		if (proof.serialManaged()) {
			ledger.lockSerial(source, proof.barcode());
		}
		var site = candidates.get(0);
		long receiptId = IdUtil.getSnowflakeNextId();
		long flowId = inStock(receiptId, actual, proof, site, amount, expiresAt);
		var flow = flows.selectOne(Wrappers.<MesWarehouseInoutEntity>lambdaQuery()
				.eq(MesWarehouseInoutEntity::getTenantId, codec.id(source.tenantId()))
				.eq(MesWarehouseInoutEntity::getFactoryCode, source.factoryCode())
				.eq(MesWarehouseInoutEntity::getId, flowId));
		require(flow != null && flow.getSourceStockId() != null && TYPE.equals(flow.getBizType())
						&& InOutEnum.IN.getCode().equals(flow.getOperateType()) && flow.getOperateNum() != null
						&& amount.compareTo(flow.getOperateNum()) == 0, "实物签收未产生完整的入库流水");
		ledger.insert(receiptId, source, command, site.name(), receiver, flow.getSourceStockId(), flowId, amount, proof.unit());
		var received = ledger.byRequest(source, command.requestId());
		require(received != null && Long.toString(receiptId).equals(received.accepted().receiptId()), "原签收账未能回读");
		return readOriginal(received, source, command, receiver);
	}

	private Accepted readOriginal(Entry entry, Source source, Receive command, String receiver) {
		var receipt = entry.accepted();
		require(source.operationId().equals(entry.operationId()) && command.operationCode().equals(entry.operationCode())
						&& command.moveId().equals(receipt.moveId()) && command.siteCode().equals(receipt.siteCode())
						&& command.scannedCode().equals(entry.scannedCode()) && receiver.equals(entry.receiver()),
				"原签收请求号的人员、实物或工位与首次提交不一致");
		return receipt;
	}

	private long inStock(long receiptId, MesProduceTaskEntity operation, Proof proof, Site site,
	                     BigDecimal amount, LocalDate expiresAt) {
		var input = new MesWarehouseLiveStockInoutDTO();
		input.setBizType(TYPE);
		input.setResourceNo("WMS-OUTSOURCE-518:" + proof.moveId());
		input.setBillId(receiptId);
		input.setBillNo(proof.outBillNo());
		input.setProduceTaskCode(operation.getCode());
		input.setRouteCode(operation.getRouteCode());
		input.setRouteName(operation.getRouteName());
		input.setMatCode(proof.materialCode());
		input.setMatName(proof.materialName());
		input.setMatUnit(proof.unit());
		input.setMatBatch(Objects.toString(proof.batch(), ""));
		input.setMatBarcode(Objects.toString(proof.barcode(), ""));
		input.setMatProduceDate(date(proof.producedAt()));
		input.setMatValidEndDate(expiresAt);
		input.setMatDetailType(MesWarehouseMatDetailTypeEnum.WIP.name());
		input.setInspectionStatus("RELEASED");
		input.setSiteCode(site.code());
		input.setSiteName(site.name());
		input.setNum(amount);
		Long flowId = stock.inStockWithFlowId(input);
		require(flowId != null && flowId > 0, "实物原件未形成真实线边入库");
		return flowId;
	}

	private List<Site> eligibleSites(Source source, MesProduceTaskEntity operation) {
		var allowed = Arrays.stream(Objects.toString(operation.getWorksiteCodes(), "").split(","))
				.map(String::trim).filter(code -> !code.isEmpty()).collect(Collectors.toUnmodifiableSet());
		var nodes = data(factoryModel.getNodesByType("STATION", source.factoryCode()), "实际工位目录暂时无法核验");
		return nodes.stream().filter(node -> node != null && Boolean.TRUE.equals(node.getStatus())
						&& "STATION".equals(node.getType()) && source.factoryCode().equals(node.getFactoryCode())
						&& node.getCode() != null && !node.getCode().isBlank() && node.getName() != null
						&& !node.getName().isBlank() && (allowed.isEmpty() || allowed.contains(node.getCode())))
				.map(node -> new Site(node.getCode(), node.getName())).toList();
	}

	private MesProduceTaskEntity operation(Source source) {
		var actual = operations.selectOne(Wrappers.<MesProduceTaskEntity>lambdaQuery()
				.eq(MesProduceTaskEntity::getTenantId, codec.id(source.tenantId()))
				.eq(MesProduceTaskEntity::getFactoryCode, source.factoryCode())
				.eq(MesProduceTaskEntity::getId, codec.id(source.operationId()))
				.eq(MesProduceTaskEntity::getTaskCode, source.taskCode())
				.eq(MesProduceTaskEntity::getCode, source.operationCode()));
		require(actual != null, "当前工厂的原委外工序已变化");
		return actual;
	}

	private BigDecimal verify(Source source, Proof proof) {
		require(proof != null && source.tenantId().equals(proof.tenantId()) && source.factoryCode().equals(proof.factoryCode())
						&& source.taskId().equals(proof.mesTaskId()) && source.operationId().equals(proof.mesOperationId())
						&& source.taskCode().equals(proof.taskCode()) && source.operationCode().equals(proof.operationCode())
						&& source.routeNodeCode().equals(proof.routeNodeCode()) && source.materialCode().equals(proof.materialCode())
						&& (HANDOVER.equals(proof.kind()) || "SUPPLIER_RETURN".equals(proof.kind())),
				"仓库实发未对应当前实际工单、工序和产品");
		codec.id(proof.moveId());
		codec.id(proof.flowId());
		codec.id(proof.stockId());
		codec.id(proof.outFlowId());
		codec.id(proof.outBillId());
		codec.id(proof.qmsTaskId());
		codec.code(proof.outBillNo(), "实发出库单", 100);
		codec.code(proof.postedAt(), "实发时间", 50);
		codec.code(proof.unit(), "原基本单位", 100);
		var amount = quantity(proof.quantity());
		require(amount.compareTo(quantity(source.quantity())) <= 0, "原实发数量超出实际工序下达量");
		if (proof.serialManaged()) {
			codec.code(proof.barcode(), "实际单件标识", 200);
			require(amount.compareTo(BigDecimal.ONE) == 0, "单件实发按实际整件签收");
		}
		return amount;
	}

	private MesOutsourceOriginService.Origin origin(String code) {
		return origins.byCode(code).orElseThrow(() -> new CheckedException("请选择实际 APS 委外工序"));
	}

	private static LocalDate date(String value) {
		if (value == null || value.isBlank()) {
			return null;
		}
		try {
			return LocalDate.parse(value);
		}
		catch (DateTimeParseException exception) {
			throw new CheckedException("原仓库实物的日期无效，请核实原凭证", exception);
		}
	}

	private static BigDecimal quantity(String value) {
		return WmsSpecialMovementQuantity.read(value);
	}

	private static <T> T data(R<T> response, String message) {
		require(response != null && response.isOk() && response.getData() != null, message);
		return response.getData();
	}
}
