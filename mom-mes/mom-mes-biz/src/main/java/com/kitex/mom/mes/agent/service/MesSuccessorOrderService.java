package com.kitex.mom.mes.agent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.agent.dto.MesProcessDeviationScopeDTO;
import com.kitex.mom.mes.agent.dto.MesProcessTelemetryScopeDTO.ExecutionWindow;
import com.kitex.mom.mes.agent.dto.MesSuccessorOrders;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.mapper.MesSuccessorOrderMapper;
import com.kitex.mom.mes.service.MesTaskService;
import com.kitex.mom.mes.service.impl.MesActualFactoryAccessService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/** 只读筛选处置完成后的可比生产工单。原单和各候选的冻结正文、实际工序段均取自同一 MES 快照。 */
@Service
@RequiredArgsConstructor
public class MesSuccessorOrderService {
    private static final int PAGE_SIZE = 5;
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final MesActualFactoryAccessService access;
    private final MesTaskService tasks;
    private final MesSuccessorOrderMapper candidates;
    private final MesProcessDeviationScopeQueryService scopes;

    /** 每页最多复核五张工单；严格按原号查一张时，沿用完全相同的范围和冻结标准。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public MesSuccessorOrders.Page read(MesSuccessorOrders.Query query) {
        String factory = access.require("read");
        Long tenant = TenantContextHolder.getTenantId();
        if (!factory.equals(query.factoryCode()) || query.current() < 1 || query.current() > 100000) {
            throw new CheckedException("复测工单查询的工厂或页码无效");
        }
        MesTaskEntity original = task(query.originalTaskCode(), factory, tenant);
        if (!Objects.equals(original.getMatCode(), query.productCode())
                || !query.originalSnapshot().equals(original.getProcessParameterSnapshotFingerprint())) {
            throw new CheckedException("原调查的产品或工单冻结标准已变化");
        }
        JsonNode standard = verifiedCatalog(original);
        List<String> codes = candidates.taskCodes(tenant, query, (query.current() - 1L) * PAGE_SIZE);
        List<MesSuccessorOrders.Order> orders = new ArrayList<>();
        for (String code : codes.stream().limit(PAGE_SIZE).toList()) {
            try {
                orders.add(assess(query, standard, code, tenant));
            } catch (CheckedException failure) {
                // 原单已核实。单张候选的历史数据缺口保留给选单人，数据库查询故障继续向上返回。
                orders.add(new MesSuccessorOrders.Order(code, false, failure.getMessage(), null, null, 0, null, null, null));
            }
        }
        return new MesSuccessorOrders.Page(tenant.toString(), factory, original.getCode(), query.originalSnapshot(),
                query.observedFrom(), query.current(), codes.size() > PAGE_SIZE, orders);
    }

    private MesSuccessorOrders.Order assess(MesSuccessorOrders.Query query, JsonNode standard, String code, Long tenant) {
        MesTaskEntity candidate = task(code, query.factoryCode(), tenant);
        if (!query.productCode().equals(candidate.getMatCode()) || !standard.equals(verifiedCatalog(candidate))) {
            throw new CheckedException("产品或冻结工艺标准不同");
        }
        var scope = scopes.inFactory(new MesProcessDeviationScopeDTO.Query().setFactoryCode(query.factoryCode())
                .setSourceType("MES_TASK").setTaskCode(code).setDeviceCode(query.deviceCode())
                .setRouteNodeCode(query.routeNodeCode()).setParameterIdentifier(query.parameterIdentifier()), query.factoryCode());
        List<ExecutionWindow> windows = scope.getWindows();
        if (!Objects.equals(scope.getProcessCode(), query.processCode()) || !Boolean.FALSE.equals(scope.getTruncated())
                || !scope.getDataGaps().isEmpty() || windows.isEmpty()) {
            throw new CheckedException("实际生产段或节点资料不完整");
        }
        LocalDateTime first = null;
        LocalDateTime last = null;
        long seconds = 0;
        LocalDateTime observedAt = LocalDateTime.now();
        for (ExecutionWindow window : windows) {
            LocalDateTime start = window.getStartTime();
            LocalDateTime end = window.getEndTime();
            if (!"CLOSED".equals(window.getSourceStatus()) || start == null || end == null
                    || !end.isAfter(start) || start.isBefore(query.observedFrom()) || end.isAfter(observedAt)) {
                throw new CheckedException("生产段尚未结束或超出复测时段");
            }
            if (last != null && start.isBefore(last)) {
                throw new CheckedException("同一设备的生产段重叠，采样归属待核实");
            }
            seconds += Duration.between(start, end).getSeconds();
            first = first == null || start.isBefore(first) ? start : first;
            last = last == null || end.isAfter(last) ? end : last;
        }
        return new MesSuccessorOrders.Order(code, true, null, first, last, windows.size(), seconds,
                candidate.getProcessParameterSnapshotFingerprint(), scope.getFactFingerprint());
    }

    private MesTaskEntity task(String code, String factory, Long tenant) {
        var rows = tasks.list(new LambdaQueryWrapper<MesTaskEntity>()
                .select(MesTaskEntity::getCode, MesTaskEntity::getMatCode,
                        MesTaskEntity::getProcessParameterStandardSnapshot, MesTaskEntity::getProcessParameterSnapshotFingerprint)
                .eq(MesTaskEntity::getTenantId, tenant).eq(MesTaskEntity::getFactoryCode, factory)
                .eq(MesTaskEntity::getCode, code).last("LIMIT 2"));
        if (rows.size() != 1) {
            throw new CheckedException("工单不存在或工单号重复");
        }
        return rows.get(0);
    }

    /** 两份原文先各自核 SHA。跨单比较只忽略目录采集时刻，数值精度、参数顺序和未知业务字段全部保留。 */
    static JsonNode verifiedCatalog(MesTaskEntity task) {
        String raw = task.getProcessParameterStandardSnapshot();
        if (raw == null || raw.isBlank()) {
            throw new CheckedException("工单缺少冻结工艺标准");
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            if (!HexFormat.of().formatHex(digest).equals(task.getProcessParameterSnapshotFingerprint())) {
                throw new CheckedException("冻结工艺标准原文校验失败");
            }
            if (!(JSON.readTree(raw) instanceof ObjectNode catalog)
                    || !"ROUTE_NODE_V2".equals(catalog.path("snapshotSchemaVersion").asText())
                    || !catalog.path("available").isBoolean() || !catalog.path("available").booleanValue()
                    || !catalog.path("parameters").isArray() || catalog.path("parameters").isEmpty()) {
                throw new CheckedException("缺少已发布的节点参数标准");
            }
            catalog.remove("resolvedAt");
            return catalog;
        } catch (JsonProcessingException invalid) {
            throw new CheckedException("工单冻结工艺标准格式异常");
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("无法校验工单冻结摘要", failure);
        }
    }
}
