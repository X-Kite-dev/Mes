package com.kitex.mom.mes.service.impl;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.dto.MesPhysicalTransformTraceDTO.Allocation;
import com.kitex.mom.mes.dto.MesPhysicalTransformTraceDTO.ExecutionSummary;
import com.kitex.mom.mes.dto.MesPhysicalTransformTraceDTO.ExecutionTrace;
import com.kitex.mom.mes.dto.MesPhysicalTransformTraceDTO.Input;
import com.kitex.mom.mes.dto.MesPhysicalTransformTraceDTO.Output;
import com.kitex.mom.mes.dto.MesPhysicalTransformTraceDTO.ReleasedInput;
import com.kitex.mom.mes.dto.MesPhysicalTransformTraceDTO.ReleasedShare;
import com.kitex.mom.mes.dto.MesPhysicalTransformTraceDTO.ReleasedTrace;
import com.kitex.mom.mes.dto.MesPhysicalTransformTraceDTO.Stock;
import com.kitex.mom.mes.dto.MesPhysicalTransformTraceDTO.StockTrace;
import com.kitex.mom.mes.mapper.MesPhysicalTransformTraceMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/** 在实际工厂范围按本次选中的库存核对转换主账、直接来源和实际流水。 */
@Service
@RequiredArgsConstructor
public class MesPhysicalTransformTraceService {

	private static final int MAX_PAGE_SIZE = 50;

	private final MesPhysicalTransformTraceMapper trace;
	private final MesPhysicalTransformCodec codec;
	private final MesActualFactoryAccessService access;

	/**
	 * 使用本厂本条放行库存的位置及实际入账关系，保留原待判产出身份。
	 *
	 * @param stockId 目标放行子库存的精确主键；隔离根和一般库存返回无关系
	 * @return 只读放行原件或准确的能力状态
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public ReleasedTrace releasedOrigin(String stockId) {
		String factory = access.require("read");
		long tenant = TenantContextHolder.getTenantId();
		long stockKey = codec.id(stockId);
		if (!trace.releasedOriginInstalled()) {
			return new ReleasedTrace("UNAVAILABLE", stockId, null);
		}
		var origin = trace.releasedOrigin(tenant, factory, stockKey);
		if (origin != null && (origin.outputSpecKey() != null || origin.equivalentUnit() != null || origin.equivalentQuantity() != null)) {
			codec.code(origin.outputSpecKey(), "联产放行原产出规格", 100);
			codec.code(origin.equivalentUnit(), "联产共同当量单位", 100);
			codec.derivedEquivalent(origin.equivalentQuantity(), "原放行实物的共同当量");
		}
		return origin == null ? new ReleasedTrace("ABSENT", stockId, null)
				: new ReleasedTrace("AVAILABLE", stockId, origin);
	}

	/**
	 * 按一条实际在制库存查询转换历史。目录未齐时返回 UNAVAILABLE，缺少实际库存时拒绝。
	 *
	 * @param stockId 精确原在制库存 ID
	 * @param page 从 1 开始的页号
	 * @param size 每页 1 至 50 条
	 * @return 当前库存的原执行关联及总数
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public StockTrace history(String stockId, int page, int size) {
		String factory = access.require("read");
		long tenant = TenantContextHolder.getTenantId();
		long stockKey = codec.id(stockId);
		if (page < 1 || size < 1 || size > MAX_PAGE_SIZE) {
			throw new CheckedException("转换追溯页码须为正数，每页最多 50 条");
		}

		boolean installed = trace.installed();
		Stock stock = requireStock(tenant, factory, stockKey, installed);
		if (!installed) {
			return new StockTrace("UNAVAILABLE", stock.stockId(), stock.identifier(), stock.materialCode(), stock.unit(),
					stock.quantity(), List.of(), null);
		}

		long total = trace.count(tenant, factory, stockKey);
		long offset = (page - 1L) * size;
		var rows = offset >= total ? List.<ExecutionSummary>of() : trace.page(tenant, factory, stockKey, size, offset);
		return new StockTrace("AVAILABLE", stock.stockId(), stock.identifier(), stock.materialCode(), stock.unit(),
				stock.quantity(), rows, total);
	}

	/**
	 * 在同一快照核对本库存关联的原执行、完整分配及实际出入库流水。
	 *
	 * @param stockId 精确原在制库存 ID
	 * @param executionId 本库存确实参与的转换执行主键
	 * @return 原执行的完整投入，产出和分配
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public ExecutionTrace detail(String stockId, String executionId) {
		String factory = access.require("read");
		long tenant = TenantContextHolder.getTenantId();
		long stockKey = codec.id(stockId);
		long executionKey = codec.id(executionId);
		boolean installed = trace.installed();
		requireStock(tenant, factory, stockKey, installed);
		if (!installed) {
			throw new CheckedException("正式转换目录尚未安装");
		}

		var execution = trace.execution(tenant, factory, stockKey, executionKey);
		if (execution == null) {
			throw new CheckedException("当前库存没有关联这笔已入账转换");
		}

		var inputs = trace.inputs(tenant, factory, executionKey);
		var outputs = trace.outputs(tenant, factory, executionKey);
		var allocations = trace.allocations(tenant, factory, executionKey);
		verify(execution, inputs, outputs, allocations);
		var released = inputs.stream().filter(input -> input.qualityReleaseReceiptId() != null).toList();
		ReleasedInput origin = null;
		if (!released.isEmpty()) {
			require(inputs.size() == 1, "正式放行再次转换须有唯一实际投入");
			origin = releasedInput(tenant, factory, executionKey, released.get(0));
		}
		return new ExecutionTrace(execution, inputs, outputs, allocations, origin);
	}

	/** 沿本次永久冻结读上游分配。已经扣减的子库存仍能按其原放行数量回查。 */
	private ReleasedInput releasedInput(long tenant, String factory, long execution, Input input) {
		var basis = trace.releasedBasis(tenant, factory, execution);
		require(basis != null && basis.snapshot() != null
						&& codec.fingerprint(MesPhysicalTransformCodec.RELEASE_SOURCE_VERSION, basis.snapshot())
								.equals(basis.sourceFingerprint()),
				"再次转换投入的原放行凭证或源指纹无法核对");
		var source = codec.objectDocument(basis.snapshot(), 16 * 1024 * 1024);
		var origin = source.path("releaseOrigin");
		var recorded = source.path("releaseShares");
		String unit = codec.code(origin.path("unit").textValue(), "放行实物单位", 100);
		String amount = origin.path("quantity").textValue();
		require(MesPhysicalTransformCodec.RELEASE_SOURCE_VERSION.equals(source.path("version").textValue())
						&& Long.toString(tenant).equals(source.path("tenantId").textValue())
						&& factory.equals(source.path("factoryCode").textValue())
						&& input.stockId().equals(origin.path("stockId").textValue())
						&& input.qualityOriginCaseId().equals(origin.path("qualityCaseId").textValue())
						&& input.qualityReleaseReceiptId().equals(origin.path("qualityReleaseReceiptId").textValue())
						&& input.sourceBirthFlowId().equals(origin.path("birthFlowId").textValue())
						&& codec.quantity(amount, false, "原放行量").compareTo(
								codec.quantity(input.quantity(), false, "实际投入量")) == 0
						&& recorded.isArray() && !recorded.isEmpty() && recorded.size() <= 50,
				"放行投入与原库存、处置号或上游来源份额不一致");
		var parent = codec.releasedParent(origin);
		String equivalentUnit = origin.path("equivalentUnit").asText(unit);
		String equivalentAmount = origin.path("equivalentQuantity").asText(amount);
		var shares = new ArrayList<ReleasedShare>();
		for (var row : recorded) {
			require(row.isObject() && (parent == null ? row.path("sourceReportId").isTextual()
					: row.path("sourceReportId").isNull()), "原放行分配的报工关系不一致");
			shares.add(new ReleasedShare(row.path("allocationId").textValue(), row.path("sourceStockId").textValue(),
					row.path("sourceReportId").textValue(), row.path("outFlowId").textValue(), row.path("sourceUnit").textValue(),
					row.path("equivalentQuantity").textValue()));
		}
		var released = new ReleasedInput(input.qualityOriginCaseId(), input.qualityReleaseReceiptId(), input.sourceBirthFlowId(),
				origin.path("executionId").textValue(), origin.path("outputId").textValue(),
				basis.sourceOutputStockId(), unit, amount, equivalentUnit, equivalentAmount, List.copyOf(shares),
				parent == null ? null : input.stockId(), parent);
		codec.verifyReleasedAncestry(released);
		return released;
	}

	/** 归档软删库存只作为真实转换的历史来源开放，不从普通停用行推定转换。 */
	private Stock requireStock(long tenant, String factory, long stockId, boolean installed) {
		Stock stock = trace.stock(tenant, factory, stockId);
		if (stock == null) {
			throw new CheckedException("当前工厂不存在这条线边在制库存");
		}
		boolean isTransformOutput = installed && stock.outputId() != null
				&& trace.hasProvenOutput(tenant, factory, stockId);
		if (stock.archived() && !isTransformOutput && !(installed && trace.hasProvenInput(tenant, factory, stockId))) {
			throw new CheckedException("当前工厂不存在这条在制库存的归档转换原件");
		}
		if (installed && stock.outputId() != null && !isTransformOutput) {
			throw new CheckedException("该库存的转换输出标记与实际入账凭证无法核对");
		}
		return stock;
	}

	/** 原入/出库凭证及每个产出的当量须核平。异常历史不显示成完整来源。 */
	private void verify(ExecutionSummary execution, List<Input> inputs, List<Output> outputs,
			List<Allocation> allocations) {
		if (inputs.isEmpty() || outputs.isEmpty() || allocations.isEmpty()
				|| inputs.stream().anyMatch(row -> row.outFlowId() == null || !hasDirectSource(row))
				|| outputs.stream().anyMatch(row -> ("GOOD".equals(row.disposition()) || "NG".equals(row.disposition()))
						&& (row.inFlowId() == null || row.resultStockId() == null))) {
			throw new CheckedException("该转换缺少实际投入、输出、分配或出入库原件");
		}
		boolean jointOutput = execution.equivalentUnit() != null;
		if (jointOutput && outputs.stream().anyMatch(this::missingOutputSpecification)) {
			throw new CheckedException("联产原账缺少逐产出物料、单位或共同当量");
		}

		Set<String> inputIds = inputs.stream().map(Input::stockId).collect(Collectors.toSet());
		Set<String> outputKeys = outputs.stream().map(Output::outputKey).collect(Collectors.toSet());
		Map<String, BigDecimal> byInput = new HashMap<>();
		Map<String, BigDecimal> byOutput = new HashMap<>();
		Set<String> allocatedStocks = allocations.stream().map(Allocation::stockId).collect(Collectors.toSet());
		if (!inputIds.equals(allocatedStocks) || allocations.stream().anyMatch(a -> !outputKeys.contains(a.outputKey()))) {
			throw new CheckedException("原转换分配与实际投入或产出范围不一致");
		}
		for (var row : allocations) {
			var quantity = new BigDecimal(row.quantity());
			byInput.merge(row.stockId(), quantity, BigDecimal::add);
			byOutput.merge(row.outputKey(), quantity, BigDecimal::add);
		}

		BigDecimal inputTotal = inputs.stream().map(row -> new BigDecimal(row.quantity()))
				.reduce(BigDecimal.ZERO, BigDecimal::add);
		BigDecimal goodTotal = outputQuantity(outputs, "GOOD", jointOutput);
		BigDecimal scrapTotal = outputQuantity(outputs, "SCRAP", jointOutput);
		BigDecimal ngTotal = outputQuantity(outputs, "NG", jointOutput);
		BigDecimal totalEquivalent = goodTotal.add(ngTotal).add(scrapTotal);
		// 同一次转换的投入使用同一冻结系数，交叉乘积避免将不同单位的数量直接相加或舍入。
		if (inputTotal.compareTo(new BigDecimal(execution.inputQuantity())) != 0
				|| goodTotal.compareTo(new BigDecimal(execution.goodQuantity())) != 0
				|| ngTotal.compareTo(new BigDecimal(execution.ngQuantity())) != 0
				|| scrapTotal.compareTo(new BigDecimal(execution.scrapQuantity())) != 0
				|| inputs.stream().anyMatch(row -> byInput.get(row.stockId()).multiply(inputTotal)
						.compareTo(new BigDecimal(row.quantity()).multiply(totalEquivalent)) != 0)
				|| outputs.stream().anyMatch(row -> outputEquivalent(row, jointOutput)
						.compareTo(byOutput.getOrDefault(row.outputKey(), BigDecimal.ZERO)) != 0)) {
			throw new CheckedException("原转换总量或逐输出来源份额不守恒");
		}
	}

	/** 每笔投入有一种直接来源。放行投入按原案件、回执和出生流水同时核对。 */
	private boolean hasDirectSource(Input row) {
		if (row.sourceReportId() != null) {
			return row.qualityOriginCaseId() == null && row.qualityReleaseReceiptId() == null && row.sourceBirthFlowId() == null;
		}
		return row.qualityOriginCaseId() != null && row.qualityReleaseReceiptId() != null && row.sourceBirthFlowId() != null;
	}

	/** 联产按实际持久化的物料规格、原生量和共同当量完整返回。 */
	private boolean missingOutputSpecification(Output row) {
		return row.outputSpecKey() == null || row.outputSpecKey().isBlank() || row.materialCode() == null
				|| row.materialCode().isBlank() || row.unit() == null || row.unit().isBlank()
				|| row.equivalentQuantity() == null || row.equivalentQuantity().isBlank();
	}

	private BigDecimal outputQuantity(List<Output> outputs, String disposition, boolean jointOutput) {
		return outputs.stream().filter(row -> disposition.equals(row.disposition())).map(row -> outputEquivalent(row, jointOutput))
				.reduce(BigDecimal.ZERO, BigDecimal::add);
	}

	/** 逐产出记账按实物单位，来源分配与执行汇总只使用共同当量。 */
	private BigDecimal outputEquivalent(Output row, boolean jointOutput) {
		return jointOutput ? codec.quantity(row.equivalentQuantity(), "MISSING".equals(row.disposition()), "联产原账当量")
				: new BigDecimal(row.quantity());
	}
}
