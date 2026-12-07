package com.kitex.mom.qms.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.mom.qms.dto.inspection.QmsOutsourceInspectionDTO.Lookup;
import com.kitex.mom.qms.dto.inspection.QmsOutsourceInspectionDTO.Proof;
import com.kitex.mom.qms.dto.inspection.QmsOutsourceInspectionDTO.Register;
import com.kitex.mom.qms.mapper.QmsOutsourceInspectionStore;
import com.kitex.mom.qms.service.InspectionPurchaseTaskService;
import com.kitex.mom.qms.service.impl.QmsOutsourceInspectionAccess.Actor;
import com.kitex.mom.wms.api.feign.RemoteWmsOutsourceInspection;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.InspectionSource;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

import static com.kitex.mom.qms.service.impl.QmsOutsourceInspectionAccess.code;
import static com.kitex.mom.qms.service.impl.QmsOutsourceInspectionAccess.literal;
import static com.kitex.mom.qms.service.impl.QmsOutsourceInspectionAccess.require;

/** 从 WMS 永久实收证明登记原生来料任务，并按同一源流水回读状态。 */
@Service
@RequiredArgsConstructor
public class QmsOutsourceInspectionService {

	private final QmsOutsourceInspectionAccess access;
	private final QmsOutsourceInspectionStore store;
	private final RemoteWmsOutsourceInspection wms;
	private final InspectionPurchaseTaskService tasks;
	private final ObjectMapper json;

	/**
	 * @param billNo 实际入库单号
	 * @return 当前仓库权限下的正式委外实际收货流水及其精确库存
	 */
	public List<InspectionSource> candidates(String billNo) {
		require(code(billNo), "请输入实际入库单号");
		var actor = access.requireFactory(false);
		store.requireReady();
		var sources = data(wms.sources(billNo), "WMS 委外实收候选暂无法核验");
		for (var source : sources) {
			assertSource(actor, source);
			require(billNo.equals(source.billNo()), "WMS 返回的来源与原入库单不一致");
		}
		return sources;
	}

	/**
	 * 针对经原仓授权核验的真实流水登记一次。任务、样本计划、初始履历和源绑定共用同一事务，
	 * 同参重试回读原号，异参拒绝并保留原样本依据。
	 *
	 * @param request 源流水主键及按原标准要求提交的样本计划
	 * @return 已创建或同参重读的永久证明，结论为空时为检测中
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
	public Proof register(Register request) {
		require(request != null, "请选择委外实收原件并填写抽样总体");
		long flowId = positiveId(request.flowId(), "实收流水");
		Long standardId = request.standardId() == null || request.standardId().isBlank()
				? null : positiveId(request.standardId(), "质量标准");
		Integer population = request.samplePopulation();
		Integer sampleCount = request.inspectionNum();
		require(population != null && population > 0, "抽样总体必须是正整数");
		require(sampleCount == null || (sampleCount > 0 && sampleCount <= population),
				"取样数须为不超过抽样总体的正整数");
		var actor = access.requireFactory(true);
		store.requireReady();

		// 登记成功后的永久重放仍核原仓权限，不要求后继原件仍可报检。
		var existing = store.findFlow(actor.tenantId(), actor.factoryCode(), flowId);
		if (existing != null) {
			access.requireWarehouseView(actor, existing.warehouseCode());
			return replay(existing, standardId, population, sampleCount);
		}

		// 初次登记必须由 WMS 按原人员令牌核验当前实际隔离原件。
		var source = data(wms.source(Long.toString(flowId)), "WMS 委外实收来源暂无法核验");
		assertSource(actor, source);
		require(Long.toString(flowId).equals(source.flowId()), "WMS 返回的流水与登记请求不一致");
		require(!source.serialManaged() || population == 1, "单件实收的抽样总体固定为 1");

		store.lockFlow(flowId);
		existing = store.findFlow(actor.tenantId(), actor.factoryCode(), flowId);
		if (existing != null) {
			return replay(existing, standardId, population, sampleCount);
		}

		long taskId = tasks.createOutsource(source, standardId, population, sampleCount);
		store.insert(taskId, source, writeSource(source), standardId, population, sampleCount);
		var registered = store.findFlow(actor.tenantId(), actor.factoryCode(), flowId);
		require(registered != null && registered.taskId() == taskId, "委外实收质检登记回读失败");
		return registered.proof();
	}

	/** 重复登记按首个任务的原参数校验，版本和签发人均以首笔成功为准。 */
	private Proof replay(QmsOutsourceInspectionStore.Binding existing, Long standardId, int population,
			Integer sampleCount) {
		require(Objects.equals(existing.requestedStandardId(), standardId)
						&& existing.samplePopulation() == population
						&& Objects.equals(existing.requestedSampleCount(), sampleCount),
				"该实收流水已有质检任务，首次登记参数与本次不一致，请查看原任务");
		return existing.proof();
	}

	/**
	 * @param taskId 来料质检任务主键
	 * @return 当前组织冻结的实收来源及签发状态，原生采购来料任务无该扩展
	 */
	public TaskView task(String taskId) {
		long id = positiveId(taskId, "质检任务");
		var actor = access.requireFactory(false);
		if (!store.installed()) {
			return null;
		}
		var row = store.findTask(actor.tenantId(), actor.factoryCode(), id, false);
		if (row == null) {
			return null;
		}
		store.requireReady();
		try {
			return new TaskView(json.readValue(row.sourceJson(), InspectionSource.class), row.proof());
		} catch (JsonProcessingException ex) {
			throw new CheckedException("委外实收冻结来源无法解析", ex);
		}
	}

	/**
	 * @param lookup 当前工厂实际原仓及最多两百条流水
	 * @return 仅已登记流水的永久凭证，查询异常按失败返回
	 */
	public List<Proof> proofs(Lookup lookup) {
		require(lookup != null && lookup.flowIds() != null && lookup.flowIds().size() <= 200,
				"一次最多回读 200 笔实际收货流水");
		var actor = access.requireProofRead(lookup.warehouseCode());
		store.requireReady();
		var flows = new LinkedHashSet<Long>();
		for (String flowId : lookup.flowIds()) {
			flows.add(positiveId(flowId, "实收流水"));
		}
		return store.proofs(actor.tenantId(), actor.factoryCode(), lookup.warehouseCode(), flows);
	}

	/** 按实际组织与 WMS 的数量/身份精度校验，只消费后端证明。 */
	private void assertSource(Actor actor, InspectionSource source) {
		require(source != null && actor.tenantId().toString().equals(source.tenantId())
						&& actor.factoryCode().equals(source.factoryCode()) && literal(source.warehouseCode())
						&& code(source.billNo()) && code(source.materialCode()) && code(source.unit())
						&& code(source.supplierCode()),
				"委外实收证明的组织或实物基础资料不完整");
		positiveId(source.flowId(), "实收流水");
		positiveId(source.orderId(), "委外申请");
		positiveId(source.operationId(), "实收作业");
		positiveId(source.stockId(), "隔离库存");
		positiveId(source.billId(), "实际入库单");
		positiveId(source.billDetailId(), "实际入库明细");
		require(source.quantity() != null && source.quantity().matches("(?:0|[1-9]\\d{0,14})(?:\\.\\d{1,6})?")
						&& new BigDecimal(source.quantity()).signum() > 0,
				"委外实收证明的入库数量无效");
		try {
			if (source.producedAt() != null) {
				LocalDate.parse(source.producedAt());
			}
		} catch (DateTimeParseException ex) {
			throw new CheckedException("委外实收证明的生产日期无效", ex);
		}
	}

	private static long positiveId(String value, String name) {
		require(value != null && value.matches("[1-9]\\d{0,18}"), name + "主键无效");
		try {
			return Long.parseLong(value);
		} catch (NumberFormatException ex) {
			throw new CheckedException(name + "主键无效", ex);
		}
	}

	private String writeSource(InspectionSource source) {
		try {
			return json.writeValueAsString(source);
		} catch (JsonProcessingException ex) {
			throw new CheckedException("委外实收来源无法冻结", ex);
		}
	}

	private static <T> T data(R<T> response, String message) {
		require(response != null && response.isOk() && response.getData() != null, message);
		return response.getData();
	}

	/**
	 * @param source WMS 冻结的原件、实际收货数量及单位
	 * @param proof QMS 同一流水登记及终判的永久证据
	 */
	@Schema(description = "原来料任务的正式委外实收扩展")
	public record TaskView(InspectionSource source, Proof proof) {
	}
}
