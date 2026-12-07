package com.kitex.mom.mes.service.impl;

import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.dto.MesPanelTraceDTO.Candidate;
import com.kitex.mom.mes.dto.MesPanelTraceDTO.ChildPass;
import com.kitex.mom.mes.dto.MesPanelTraceDTO.Continuation;
import com.kitex.mom.mes.dto.MesPanelTraceDTO.Detail;
import com.kitex.mom.mes.dto.MesPanelTraceDTO.Position;
import com.kitex.mom.mes.dto.MesPanelTraceDTO.Search;
import com.kitex.mom.mes.dto.MesPanelTraceDTO.Source;
import com.kitex.mom.mes.dto.MesPhysicalPositionSurveyDTO.PositionSpecification;
import com.kitex.mom.mes.dto.MesPhysicalPositionSurveyDTO.Slot;
import com.kitex.mom.mes.dto.MesPhysicalTransformTraceDTO.ExecutionTrace;
import com.kitex.mom.mes.mapper.MesPanelTraceMapper;
import com.kitex.mom.mes.mapper.MesPanelTraceMapper.ConsumedPosition;
import com.kitex.mom.mes.service.MesPhysicalPositionSurveyService;
import com.kitex.mom.mes.service.MesPhysicalPositionSurveyService.PanelEvidence;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/** 沿实际扫码、原母板观察和永久产出查证每一板位，不读取当前工程重算历史。 */
@Service
@RequiredArgsConstructor
public class MesPanelTraceService {

	private static final int PAGE_SIZE = 20;
	private static final Set<String> STOCK_OUTPUTS = Set.of("GOOD", "NG");

	private final MesActualFactoryAccessService access;
	private final MesPanelTraceMapper mapper;
	private final MesPhysicalPositionSurveyService surveys;
	private final MesPhysicalTransformTraceService rounds;
	private final MesPhysicalTransformCodec codec;

	/**
	 * 按完整扫描码查真实候选，保留外码复用后的不同原采集以及子板焦点。
	 * @param scanCode 工装母板码、生产时的原扫码或拆板子件 SN
	 * @param page 页号从一开始，每页二十条
	 * @return 当前厂候选及是否还有下一页
	 */
	@Transactional(readOnly = true)
	public Search search(String scanCode, int page) {
		Scope scope = scope();
		// 历史报工可能保留合法的 Unicode 边界字符，查询仅匹配实际原文。
		require(scanCode != null && !scanCode.isEmpty() && scanCode.length() <= 200 && scanCode.indexOf('\0') < 0,
				"请输入实际完整扫码，最多 200 字符");
		require(page >= 1, "拼板追溯页号须为正整数");
		List<Candidate> matches = mapper.candidates(scope.tenant(), scope.factory(), scanCode,
				(page - 1L) * PAGE_SIZE, PAGE_SIZE + 1);
		boolean more = matches.size() > PAGE_SIZE;
		return new Search(Long.toString(scope.tenant()), scope.factory(), scanCode,
				more ? List.copyOf(matches.subList(0, PAGE_SIZE)) : matches, more);
	}

	/**
	 * 读取同一次原采集的全部板位、报工和生产来源。子件按永久输出 ID 定位。
	 * @param surveyId 用户选定的实际原采集 ID 文本
	 * @param outputId 扫子件时的永久输出 ID 文本，母板入口可空
	 * @return 原母板、原确认、来源报工及跨轮次逐位结果
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Detail detail(String surveyId, String outputId) {
		Scope scope = scope();
		long surveyKey = codec.id(surveyId);
		String selected = outputId == null ? null : codec.id(outputId).toString();
		PanelEvidence original = surveys.panelEvidence(scope.tenant(), scope.factory(), surveyKey);
		var header = original.row();
		List<Source> sources = mapper.sources(scope.tenant(), scope.factory(), surveyKey);
		require(!sources.isEmpty() && sources.stream().allMatch(row -> row.sourceReportId() != null),
				"原母板的生产报工缺失，无法核对拆板来源");
		var positions = positions(original, mapper.consumed(scope.tenant(), scope.factory(), surveyKey));
		String focusedPosition = selected == null ? null : positions.stream()
				.filter(row -> selected.equals(row.outputId())).findFirst().map(Position::positionCode).orElse(null);
		require(selected == null || focusedPosition != null, "指定子板不属于当前原母板采集");
		var decision = original.receipt().getEvents().stream()
				.filter(event -> "CONFIRM".equals(event.getAction())).findFirst().orElse(null);
		Candidate panel = new Candidate(surveyId, selected, focusedPosition, header.getCanonicalIdentifier(),
				header.getMaterialCode(), header.getLayoutCode(), header.getStatus(), header.getObservedTime().toString());
		return new Detail(Long.toString(scope.tenant()), scope.factory(), panel, header.getRequestId(),
				header.getStandardId().toString(), header.getActorCode(), decision == null ? null : decision.getActorCode(),
				decision == null ? null : decision.getOccurredTime(), sources, positions);
	}

	/**
	 * 展开选定板位所属原轮次的真实输入、输出、来源份额和流水，复用库存转换原件校验。
	 * @param surveyId 当前已选的原母板采集 ID 文本
	 * @param executionId 要看的实际拆板轮次 ID 文本
	 * @return 同一轮的全部实际投入产出与原流水
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public ExecutionTrace round(String surveyId, String executionId) {
		Scope scope = scope();
		String stock = mapper.provenRoundStock(scope.tenant(), scope.factory(), codec.id(surveyId), codec.id(executionId));
		require(stock != null, "当前母板没有关联此拆板原轮次");
		return rounds.detail(stock, executionId);
	}

	/**
	 * 沿当前原母板的一块实际子件读取验放和续站凭证。指定板位、实际工厂及库存证据任一不符则拒绝。
	 * @param surveyId 已选母板原采集 ID 文本
	 * @param outputId 已选子板永久输出 ID 文本
	 * @param page 页号从一开始
	 * @return 原验放凭证及该子件实际续站、异岗归还履历
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Continuation continuation(String surveyId, String outputId, int page) {
		Scope scope = scope();
		long surveyKey = codec.id(surveyId);
		long outputKey = codec.id(outputId);
		require(page >= 1, "子板续站履历页号须为正整数");
		var selected = mapper.consumed(scope.tenant(), scope.factory(), surveyKey).stream()
				.filter(row -> Long.toString(outputKey).equals(row.outputId())).findFirst().orElse(null);
		require(selected != null && STOCK_OUTPUTS.contains(selected.disposition())
				&& selected.stockId() != null && selected.birthFlowId() != null, "所选板位没有可核对的原子板库存");

		boolean available = mapper.continuationAvailable();
		var release = "NG".equals(selected.disposition()) && mapper.releaseAvailable()
				? mapper.childRelease(scope.tenant(), scope.factory(), outputKey) : null;
		List<ChildPass> matches = available ? mapper.childPasses(scope.tenant(), scope.factory(), outputKey,
				(page - 1L) * PAGE_SIZE, PAGE_SIZE + 1) : List.of();
		require(matches.stream().allMatch(row -> row.outFlowId() != null
				&& (row.restoreFlowId() == null || row.reverseRequestNo() != null)),
				"原子板续站扣减或冲销凭证缺失，请核对原件库存流水");
		boolean more = matches.size() > PAGE_SIZE;
		return new Continuation(Long.toString(scope.tenant()), scope.factory(), Long.toString(surveyKey),
				Long.toString(outputKey), available, release,
				more ? List.copyOf(matches.subList(0, PAGE_SIZE)) : matches, more);
	}

	/** 每个板位按原布局映射。只有正式消费、输出和实际出生互证时才标为已拆。 */
	private List<Position> positions(PanelEvidence original, List<ConsumedPosition> used) {
		require(used.isEmpty() || "CONFIRMED".equals(original.row().getStatus()), "未确认母板出现已执行板位，请核对原账");
		Map<String, Slot> observed = original.positions().stream()
				.collect(Collectors.toMap(Slot::getPositionCode, Function.identity()));
		require(observed.keySet().equals(Set.copyOf(original.positionCodes())), "原采集与冻结板位全集不一致");
		Map<String, PositionSpecification> specifications = new HashMap<>();
		var frozen = original.receipt().getPositionSpecifications();
		if (frozen != null) {
			frozen.forEach(row -> specifications.put(row.positionCode(), row));
		}
		Map<String, ConsumedPosition> produced = new HashMap<>();
		for (var row : used) {
			require(observed.containsKey(row.positionCode()) && produced.putIfAbsent(row.positionCode(), row) == null,
					"原母板有越界或重复消费板位");
		}
		List<Position> result = new ArrayList<>();
		for (String code : original.positionCodes()) {
			String presence = observed.get(code).getPresence();
			var specification = specifications.get(code);
			String material = specification == null ? original.row().getMaterialCode() : specification.materialCode();
			String unit = specification == null ? original.outputUnit() : specification.unit();
			var row = produced.get(code);
			if (row == null) {
				result.add(new Position(code, presence, material, unit, null, null, null, null, null, null, null, null, null, null));
			}
			else {
				result.add(verifiedPosition(presence, material, unit, row));
			}
		}
		return List.copyOf(result);
	}

	/** 原缺位留零量无流水；原合格和待判均须有准确出生库存及入库流水。 */
	private Position verifiedPosition(String presence, String material, String unit, ConsumedPosition row) {
		require(row.outputId() != null && row.executionId() != null && row.requestId() != null
				&& row.executionSurveyRequestId() != null && row.appliedAt() != null
				&& material.equals(row.materialCode()) && unit.equals(row.unit()), "板位实际拆板及原工程物料无法核对");
		boolean missing = "MISSING".equals(row.disposition());
		boolean stocked = STOCK_OUTPUTS.contains(row.disposition());
		codec.quantity(row.quantity(), missing, "原板位产量");
		require(missing ? "MISSING".equals(row.executionPresence()) && "0".equals(row.quantity()) && row.childCode() == null
				: "STOCKED".equals(row.executionPresence()) && row.childCode() != null && (stocked || "SCRAP".equals(row.disposition())),
				"原板位实际产出和原现场观察不一致");
		require(stocked ? row.stockId() != null && row.birthFlowId() != null : row.stockId() == null && row.birthFlowId() == null,
				"原子板的实际出生流水无法核对");
		return new Position(row.positionCode(), presence, material, unit, row.executionId(), row.requestId(),
				row.executionSurveyRequestId(), row.appliedAt(), row.outputId(), row.childCode(), row.disposition(), row.quantity(),
				row.stockId(), row.birthFlowId());
	}

	/** 查询始终以当前真实组织为准，旧目录缺失应明确报错。 */
	private Scope scope() {
		String factory = access.require("read");
		require(mapper.available(), "当前 MES 缺少拼板永久账目录");
		return new Scope(TenantContextHolder.getTenantId(), factory);
	}

	/** 已核权限的原组织。 */
	private record Scope(long tenant, String factory) {
	}
}
