package com.kitex.mom.mes.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.mom.mdm.feign.RemoteFactoryModelService;
import com.kitex.mom.mdm.vo.MdmFactoryModelAncestorVO;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.vo.MesDispatchAllocationVO.Worksite;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 为派工、接收和开工核对工厂建模的启用位置、原路线节点的工位绑定以及 APS 资源约束。 */
@Component
@RequiredArgsConstructor
public class MesDispatchWorksites {

	private final RemoteFactoryModelService models;
	private final ObjectMapper json;

	/** 每张工单一次读取当前实名工厂的位置。提交必须重新读取，原派工回执不调用此方法。 */
	Catalog load(MesTaskEntity order) {
		return load(order, null);
	}

	/** 接收或开工只重读所选工位；MDM 仍会返回工厂内该编码的全部匹配。 */
	private Catalog load(MesTaskEntity order, String stationCode) {
		var stations = activeStations(order.getFactoryCode(), stationCode);
		Map<String, JsonNode> nodes = new HashMap<>();
		Map<String, JsonNode> processes = new HashMap<>();
		if (hasText(order.getProcessRouteSnapshot())) {
			JsonNode routes = parse(order.getProcessRouteSnapshot());
			if (!routes.isArray()) {
				throw new CheckedException("原工单路线快照格式不正确，无法核对工位");
			}
			for (var route : routes) {
				String node = route.path("routeNodeCode").asText("");
				if (hasText(node) && nodes.putIfAbsent(node, route) != null) {
					throw new CheckedException("原工单路线存在重复节点，无法核对工位");
				}
				String process = route.path("processCode").asText(route.path("routeCode").asText(""));
				if (hasText(process)) {
					// 老工序没有稳定节点号时只有唯一主工序可证明归属，重复项保留歧义标记。
					processes.merge(process, route, (first, second) -> NullNode.instance);
				}
			}
		}
		return new Catalog(order.getWorkshopCode(), stations, nodes, processes);
	}

	/** 读取本次核验的启用工位；跨工厂、缺失层级及同厂重码沿用派工目录的核验规则。 */
	private Map<String, MdmFactoryModelAncestorVO> activeStations(String factoryCode, String stationCode) {
		R<List<MdmFactoryModelAncestorVO>> response;
		try {
			response = models.dispatchStations(factoryCode, stationCode);
		} catch (RuntimeException failure) {
			throw new CheckedException("读取当前工厂的启用工位失败，请核实 MDM 服务与工厂权限", failure);
		}
		if (response == null || !response.isOk() || response.getData() == null) {
			throw new CheckedException("读取当前工厂的启用工位失败，请核实 MDM 服务与工厂权限");
		}
		Map<String, MdmFactoryModelAncestorVO> stations = new HashMap<>();
		Set<String> duplicates = new HashSet<>();
		for (var site : response.getData()) {
			if (site == null || !Objects.equals(factoryCode, site.getFactoryCode())
					|| site.getFactoryId() == null || site.getWorkshopId() == null
					|| site.getLineId() == null || site.getStationId() == null
					|| !hasText(site.getStationCode()) || !hasText(site.getLineCode()) || !hasText(site.getWorkshopCode())) {
				throw new CheckedException("工厂建模返回的工位归属不完整");
			}
			if (stations.putIfAbsent(site.getStationCode(), site) != null) {
				duplicates.add(site.getStationCode());
			}
		}
		// 工站按编码领取任务。同一工厂有两个活节点使用同码时，两者都不能作为新派工位置。
		duplicates.forEach(stations::remove);
		return stations;
	}

	/** 无单一车间的派工只在所选工位确实属于当前车间时进入现场待办。 */
	boolean belongsToWorkshop(String factoryCode, String workshopCode, String stationCode) {
		var station = activeStations(factoryCode, stationCode).get(stationCode);
		return station != null && workshopCode.equals(station.getWorkshopCode());
	}

	/**
	 * 将原派工分配的工位与当前可执行位置取交集。接收可在原分配中选择，接收后只核实际站。
	 * @param assigned 原派工分配的工位，不以原工序的其他备选站代替
	 * @param selected 需核验的实际工位；为空时列出原派工仍可接收的位置
	 */
	List<Worksite> executionSites(MesTaskEntity order, MesProduceTaskEntity operation,
			List<String> assigned, String selected) {
		if (assigned.isEmpty() || (selected != null && !assigned.contains(selected))) {
			return List.of();
		}
		String lookup = selected;
		if (lookup == null && assigned.size() == 1) {
			lookup = assigned.get(0);
		}
		var options = eligible(load(order, lookup), operation);
		return options.stream()
				.filter(site -> assigned.contains(site.code()) && (selected == null || selected.equals(site.code())))
				.toList();
	}

	/** 按原工序编码顺序返回本次可选工位，旧平面快照只按其实际保存的编码核对。 */
	List<Worksite> eligible(Catalog catalog, MesProduceTaskEntity operation) {
		JsonNode node = catalog.nodes().get(operation.getSourceRouteNodeCode());
		if (node == null && (!hasText(operation.getSourceRouteNodeCode()) || catalog.nodes().isEmpty())) {
			node = catalog.processes().get(operation.getRouteCode());
		}
		if ((node == null && !catalog.nodes().isEmpty()) || (node != null && node.isNull())) {
			throw new CheckedException("原工序与工单冻结路线节点不一致，无法核对工位");
		}
		JsonNode aps = hasText(operation.getApsOperationSnapshot()) ? parse(operation.getApsOperationSnapshot()) : null;
		if (aps != null && !aps.isObject()) {
			throw new CheckedException("原工序 APS 资源快照格式不正确");
		}
		Map<String, JsonNode> original = new HashMap<>();
		if (node != null) {
			JsonNode works = node.path("mdmProcessProcedureWorkList");
			if (node.hasNonNull("mdmProcessProcedureWorkList") && !works.isArray()) {
				throw new CheckedException("原路线节点缺少工位清单，无法核对派工位置");
			}
			for (var work : works) {
				boolean structured = work.has("actual") || work.has("binding");
				JsonNode actual = work.path("actual");
				String code = structured ? actual.path("stationCode").asText("") : work.path("workCode").asText("");
				if (!hasText(code) || original.putIfAbsent(code, actual) != null) {
					throw new CheckedException("冻结节点的工作中心缺少唯一编码");
				}
			}
		}
		Set<String> seen = new HashSet<>();
		List<Worksite> result = new ArrayList<>();
		if (!hasText(operation.getWorksiteCodes())) {
			return result;
		}
		for (String entry : operation.getWorksiteCodes().split(",")) {
			String code = entry.trim();
			var site = catalog.stations().get(code);
			if (!seen.add(code) || site == null || !matchesOptional(catalog.workshop(), site.getWorkshopCode())
					|| !matchesOptional(operation.getPlannedWorksiteCode(), site.getStationCode())
					|| !matchesResource(aps, site)) {
				continue;
			}
			var actual = original.get(site.getStationCode());
			if (!original.isEmpty() && (actual == null || !matchesLocation(actual, site))) {
				continue;
			}
			result.add(new Worksite(site.getStationCode(), site.getStationName(), site.getLineCode(), site.getLineName(),
					site.getWorkshopCode(), site.getWorkshopName()));
		}
		return result;
	}

	/** 实际位置按主键比对，允许工位更名，同码重建或移线须重新核定路线。 */
	private static boolean matchesLocation(JsonNode actual, MdmFactoryModelAncestorVO site) {
		return actual.isMissingNode()
				|| (site.getStationId().toString().equals(actual.path("stationId").asText())
				&& site.getLineId().toString().equals(actual.path("lineId").asText())
				&& site.getWorkshopId().toString().equals(actual.path("workshopId").asText())
				&& site.getFactoryId().toString().equals(actual.path("factoryId").asText()));
	}

	/** APS 若按产线或车间排产，只有其下实际启用的工位可承接。其余资源沿原专业校验。 */
	private static boolean matchesResource(JsonNode aps, MdmFactoryModelAncestorVO site) {
		if (aps == null) {
			return true;
		}
		String code = aps.path("resourceCode").asText("");
		return switch (aps.path("resourceType").asText("").toUpperCase(Locale.ROOT)) {
			case "STATION" -> code.equals(site.getStationCode());
			case "LINE" -> code.equals(site.getLineCode());
			case "WORKSHOP" -> code.equals(site.getWorkshopCode());
			default -> true;
		};
	}

	private JsonNode parse(String snapshot) {
		try {
			return json.readTree(snapshot);
		} catch (JsonProcessingException failure) {
			throw new CheckedException("派工无法解析原路线或 APS 资源快照", failure);
		}
	}

	private static boolean hasText(String value) {
		return value != null && !value.isBlank();
	}

	private static boolean matchesOptional(String expected, String actual) {
		return !hasText(expected) || expected.equals(actual);
	}

	/** 单次读取的工单车间、实际位置及冻结路线节点，仅在本次候选查询或提交中使用。 */
	record Catalog(String workshop, Map<String, MdmFactoryModelAncestorVO> stations,
			Map<String, JsonNode> nodes, Map<String, JsonNode> processes) {
	}
}
