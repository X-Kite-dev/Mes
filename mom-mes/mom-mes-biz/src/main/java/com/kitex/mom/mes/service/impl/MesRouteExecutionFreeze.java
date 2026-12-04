package com.kitex.mom.mes.service.impl;

import cn.hutool.json.JSONUtil;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mdm.support.MdmProcessTimingPolicy;
import com.kitex.mom.mdm.support.MdmRouteNodeTimingPolicy;
import com.kitex.mom.mes.dto.MdmProcessRouteWorkingDTO;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;

import java.util.*;

/**
 * 新下达的完整节点执行合同；只使用本次原路线快照，不查询当前工程来补历史。
 */
final class MesRouteExecutionFreeze {
    static final String VERSION = "NODE_EXECUTION_V1";
    private static final JsonMapper APPROVED_GRAPH_JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    private MesRouteExecutionFreeze() {
    }

    /**
     * 批返工只恢复批准的真实单节点，保留原图、SOP和物料清单字节供数据库复核。
     */
    static void verifyApprovedBatch(MesTaskEntity task, List<MdmProcessRouteWorkingDTO> routes) {
        String message = "批返工工艺须使用已批准的唯一原执行节点，请核对原工艺和执行方案";
        try {
            JsonNode graph = APPROVED_GRAPH_JSON.readTree(task.getProcessRouteSnapshot());
            require(graph.isArray() && graph.size() == 1 && routes.size() == 1, message);
            JsonNode node = graph.get(0);
            MdmProcessRouteWorkingDTO route = routes.get(0);
            require(VERSION.equals(node.path("routeExecutionSchemaVersion").textValue())
                            && Objects.equals(task.getReworkRouteNodeCode(), node.path("routeNodeCode").textValue())
                            && Objects.equals(task.getReworkRouteNodeCode(), route.getRouteNodeCode())
                            && Objects.equals(task.getReworkProcessCode(), process(route))
                            && "0".equals(route.getIsInspection())
                            && node.path("orderNum").isIntegralNumber() && node.path("orderNum").asInt() == 1
                            && node.path("routeOrder").isIntegralNumber() && node.path("routeOrder").asInt() == 1
                            && node.path("lastRoute").isBoolean() && node.path("lastRoute").asBoolean()
                            && "0".equals(node.path("isInspection").textValue()), message);
            for (String field : List.of("preRouteNodeCodes", "nextRouteNodeCodes", "preRouteCode", "nextRouteCode")) {
                require(node.path(field).isArray() && node.path(field).isEmpty(), message);
            }
            // 原批返工的跨单等待由批准的时间策略控制。节点本身不应引用原路线的其他工序。
            require(node.path("nodeTimingRulesJson").isMissingNode() || node.path("nodeTimingRulesJson").isNull(), message);
            require(node.path("timingRulesJson").isMissingNode() || node.path("timingRulesJson").isNull(), message);
            prepare(task.getProcessRouteSnapshot(), routes);
        } catch (JsonProcessingException invalid) {
            throw new CheckedException(message, invalid);
        }
    }

    /**
     * 旧唯一图在本次下达时无损投影；未知工程属性、附件与正式SOP原文保留。
     */
    static String prepare(String snapshot, List<MdmProcessRouteWorkingDTO> routes) {
        if (routes.stream().allMatch(row -> row.getRouteNodeCode() == null)) return snapshot;
        Map<String, String> nodeProcesses = new LinkedHashMap<>();
        Map<String, String> modes = new LinkedHashMap<>();
        for (var row : routes) {
            String process = process(row);
            require(row.getRouteNodeCode() != null && row.getRouteNodeCode().matches("RN-[1-9][0-9]{0,18}")
                            && process != null && !process.isBlank()
                            && row.getPreRouteNodeCodes() != null && row.getNextRouteNodeCodes() != null,
                    "下达路线节点身份或节点关系不完整");
            require(nodeProcesses.putIfAbsent(row.getRouteNodeCode(), process) == null,
                    "下达路线节点身份重复");
            modes.put(row.getRouteNodeCode(), row.getType());
        }
        boolean uniqueProcesses = nodeProcesses.values().stream().distinct().count() == nodeProcesses.size();
        Map<String, Set<String>> predecessors = new LinkedHashMap<>();
        for (var row : routes) {
            require(same(row.getPreRouteCode(), project(row.getPreRouteNodeCodes(), nodeProcesses))
                            && same(row.getNextRouteCode(), project(row.getNextRouteNodeCodes(), nodeProcesses)),
                    "冻结节点关系与主工序投影不一致");
            predecessors.put(row.getRouteNodeCode(),
                    new LinkedHashSet<>(Arrays.asList(row.getPreRouteNodeCodes())));
        }
        Map<String, MdmProcessRouteWorkingDTO> byNode = new LinkedHashMap<>();
        for (var row : routes) {
            String timing = row.getNodeTimingRulesJson();
            timing = MdmRouteNodeTimingPolicy.normalize(timing, Map.of(), row.getRouteNodeCode(),
                    MdmProcessTimingPolicy.ancestors(row.getRouteNodeCode(), predecessors), modes);
            if (uniqueProcesses) {
                // 一对一图仍核旧投影；重复主工序图只允许原生节点规则，旧字段必须为空。
                require(Objects.equals(MdmProcessTimingPolicy.parse(
                                        MdmRouteNodeTimingPolicy.toLegacy(timing, nodeProcesses)).rules(),
                                MdmProcessTimingPolicy.parse(row.getTimingRulesJson()).rules()),
                        "节点时间规则与主工序投影不一致");
            } else {
                require(row.getTimingRulesJson() == null || row.getTimingRulesJson().isBlank(),
                        "重复主工序图不能夹带有歧义的旧时间规则");
            }
            row.setNodeTimingRulesJson(timing);
            byNode.put(row.getRouteNodeCode(), row);
        }
        var original = JSONUtil.parseArray(snapshot);
        require(original.size() == routes.size(), "下达原图数量变化，不能缩减冻结范围");
        Set<String> visited = new LinkedHashSet<>();
        for (int i = 0; i < original.size(); i++) {
            var item = original.getJSONObject(i);
            var row = byNode.get(item.getStr("routeNodeCode"));
            require(row != null && visited.add(row.getRouteNodeCode()), "下达原图节点缺失或重复");
            item.set("routeExecutionSchemaVersion", VERSION);
            item.set("preRouteNodeCodes", row.getPreRouteNodeCodes());
            item.set("nextRouteNodeCodes", row.getNextRouteNodeCodes());
            item.set("nodeTimingRulesJson", row.getNodeTimingRulesJson());
            item.set("preRouteCode", row.getPreRouteCode());
            item.set("nextRouteCode", row.getNextRouteCode());
            item.set("orderNum", row.getOrderNum());
            item.set("routeOrder", row.getRouteOrder());
            item.set("timingRulesJson", row.getTimingRulesJson());
        }
        return original.toString();
    }

    static void apply(MdmProcessRouteWorkingDTO route, MesProduceTaskEntity target) {
        if (route.getRouteNodeCode() == null) return;
        require(route.getPreRouteNodeCodes() != null && route.getNextRouteNodeCodes() != null,
                "节点执行合同未准备完成");
        target.setRouteExecutionSchemaVersion(VERSION);
        target.setPredecessorNodeCodes(String.join(",", route.getPreRouteNodeCodes()));
        target.setSuccessorNodeCodes(String.join(",", route.getNextRouteNodeCodes()));
        target.setNodeTimingRulesJson(route.getNodeTimingRulesJson());
        target.setLastRoute(route.getNextRouteNodeCodes().length == 0);
    }

    private static String[] project(String[] values, Map<String, String> nodeProcesses) {
        if (values == null) return new String[0];
        return Arrays.stream(values).map(value -> {
            String process = nodeProcesses.get(value);
            require(process != null, "冻结关系指向原图外的路线节点：" + value);
            return process;
        }).toArray(String[]::new);
    }

    private static boolean same(String[] left, String[] right) {
        return left != null && right != null && Arrays.equals(left, right);
    }

    private static String process(MdmProcessRouteWorkingDTO row) {
        return row.getProcessCode() == null || row.getProcessCode().isBlank() ? row.getRouteCode() : row.getProcessCode();
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new CheckedException(message);
    }
}
