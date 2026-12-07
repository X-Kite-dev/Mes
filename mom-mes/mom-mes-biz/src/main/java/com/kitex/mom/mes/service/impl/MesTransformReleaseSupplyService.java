package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.service.MomUser;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.entity.MesWarehouseFeedEntity;
import com.kitex.mom.mes.mapper.MesTransformReleaseSupplyMapper;
import com.kitex.mom.mes.service.MesWarehouseFeedBirthService;
import com.kitex.mom.mes.service.MesWarehouseFeedService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.Set;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/** 本人以正式放行后代为指定原件投料，记录真实出库和原派工投料出生。 */
@Service
@RequiredArgsConstructor
public class MesTransformReleaseSupplyService {
    private static final Set<String> KEYS = Set.of("requestId", "expectedTenantId", "expectedFactoryCode",
            "expectedActorUserId", "sourceStockId", "qualityReleaseReceiptId", "birthFlowId", "taskCode",
            "arrangeCode", "produceTaskCode", "receivingWorksiteCode", "requirementMaterialCode", "expectedUnit",
            "quantity", "expectedAvailableQuantity", "reason");

    private final MesActualFactoryAccessService access;
    private final MesPhysicalTransformCodec codec;
    private final MesWarehouseFeedCommandCodec requestCodec;
    private final MesTransformReleaseSupplyMapper mapper;
    private final MesWarehouseFeedService feeds;
    private final MesWarehouseFeedBirthService births;
    private final MesPhysicalTransformSourceScopeLock sourceScope;

    /** 按精确放行库存读取原始质量和库存余额，读取不预留来源。 */
    @Transactional(readOnly = true)
    public JsonNode prepare(String stockId) {
        var owner = owner("read");
        ready();
        var origin = origin(owner, codec.id(stockId));
        scope(origin, owner);
        return origin;
    }

    /** 相同本人、原号和原文只执行一次；原号回读先于任何新库存锁和扣量。 */
    @Transactional(rollbackFor = Exception.class)
    public JsonNode execute(String raw) {
        var owner = owner("write");
        var command = codec.objectDocument(raw, 64 * 1024);
        require(command.size() == KEYS.size()
                && KEYS.stream().allMatch(key -> command.path(key).isTextual()), "放行供料须提交完整原文");
        String requestId = text(command, "requestId");
        requestCodec.requestId(requestId);
        require(text(command, "expectedTenantId").equals(Long.toString(owner.tenant()))
                && text(command, "expectedFactoryCode").equals(owner.factory())
                && text(command, "expectedActorUserId").equals(Long.toString(owner.actor())), "供料认证身份或工厂已变化");
        ready();
        require(Boolean.TRUE.equals(mapper.lock("MES_TRANSFORM_RELEASE_SUPPLY_485:" + owner.tenant() + ":" + requestId)),
                "原请求正在处理，请保留原号查询");
        String saved = mapper.original(owner.tenant(), owner.factory(), requestId, owner.actor());
        if (saved != null) {
            var result = read(saved);
            require(raw.equals(result.path("originalRaw").textValue()), "同一原号已经用于不同原文");
            result.remove("originalRaw");
            return result;
        }

        long stockId = codec.id(text(command, "sourceStockId"));
        long qualityReceipt = codec.id(text(command, "qualityReleaseReceiptId"));
        long birthFlow = codec.id(text(command, "birthFlowId"));
        // 与交仓共用实际工厂源域，先于目标工单和库存行锁。
        sourceScope.acquire(owner.tenant(), owner.factory());
        var source = origin(owner, stockId);
        for (String key : Set.of("taskCode", "arrangeCode", "produceTaskCode", "receivingWorksiteCode",
                "requirementMaterialCode", "expectedUnit")) {
            codec.code(text(command, key), key, 100);
        }
        String reason = text(command, "reason");
        codec.reason(reason);
        require(reason.length() <= 500, "供料原因不得超过500字");
        BigDecimal quantity = codec.quantity(text(command, "quantity"), false, "实际供料数量");
        BigDecimal before = codec.quantity(text(command, "expectedAvailableQuantity"), false, "原库存读数");
        require(text(source, "qualityReleaseReceiptId").equals(Long.toString(qualityReceipt))
                && text(source, "birthFlowId").equals(Long.toString(birthFlow))
                && text(source, "unit").equals(text(command, "expectedUnit"))
                && new BigDecimal(text(source, "availableQuantity")).compareTo(before) == 0
                && quantity.compareTo(before) <= 0
                && (!"SN".equals(text(source, "objectType")) || quantity.compareTo(BigDecimal.ONE) == 0),
                "正式放行原件、单位或可用数量已变化，单件必须整件供料");
        long id = IdWorker.getId();
        require(Boolean.TRUE.equals(mapper.begin(id, owner.tenant(), owner.factory(), owner.actor(), owner.account(), raw)),
                "放行供料原件无法冻结，请按原单核对");
        var feed = feeds.saveTransformReleaseFeed(feed(command, source, quantity),
                stockId, qualityReceipt, before, text(command, "receivingWorksiteCode"));
        var proof = births.evidence(feed.getId());
        require("RECORDED".equals(proof.status()) && proof.sources().size() == 1
                && Objects.equals(proof.sources().get(0).getStockId(), stockId), "缺少本次实际投料出库唯一来源");
        var result = read(mapper.finish(id, owner.tenant(), owner.factory(), owner.actor(),
                feed.getId(), proof.sources().get(0).getOutflowId()));
        result.remove("originalRaw");
        return result;
    }

    /** 只返回当前本人、原工厂的永久回执，空原号返回明确ABSENT。 */
    @Transactional(readOnly = true)
    public JsonNode receipt(String requestId) {
        requestCodec.requestId(requestId);
        var owner = owner("read");
        ready();
        String matched = mapper.original(owner.tenant(), owner.factory(), requestId, owner.actor());
        if (matched == null) {
            var result = JsonNodeFactory.instance.objectNode();
            scope(result, owner);
            return result.put("status", "ABSENT").put("requestId", requestId);
        }
        var result = read(matched);
        result.remove("originalRaw");
        return result;
    }

    private MesWarehouseFeedEntity feed(JsonNode command, JsonNode source, BigDecimal quantity) {
        var row = new MesWarehouseFeedEntity();
        row.setTaskCode(text(command, "taskCode"));
        row.setArrangeCode(text(command, "arrangeCode"));
        row.setProduceTaskCode(text(command, "produceTaskCode"));
        row.setRequirementMatCode(text(command, "requirementMaterialCode"));
        row.setMatCode(text(source, "materialCode"));
        row.setMatUnit(text(source, "unit"));
        row.setFeedNum(quantity);
        return row;
    }

    private ObjectNode origin(Owner owner, long stockId) {
        var result = read(mapper.origin(owner.tenant(), owner.factory(), stockId));
        require(Long.toString(stockId).equals(text(result, "stockId")), "实际放行库存身份与请求不一致");
        return result;
    }

    private ObjectNode read(String value) {
        require(value != null, "当前工厂未核到有效原放行库存或永久供料凭证");
        return (ObjectNode) codec.objectDocument(value, 256 * 1024);
    }

    private Owner owner(String permission) {
        String factory = access.require(permission);
        MomUser user = SecurityUtils.getUser();
        Long tenant = TenantContextHolder.getTenantId();
        require(tenant != null && user != null && user.getId() != null, "放行供料须实名选定当前工厂");
        return new Owner(tenant, factory, user.getId(), user.getUsername());
    }

    private void scope(ObjectNode result, Owner owner) {
        result.put("tenantId", Long.toString(owner.tenant()));
        result.put("factoryCode", owner.factory());
        result.put("actorUserId", Long.toString(owner.actor()));
    }

    private void ready() {
        require(Boolean.TRUE.equals(mapper.installed()) && Boolean.TRUE.equals(mapper.ready()),
                "转换放行供料尚未就绪，请核对V4第485节数据库升级");
    }

    private String text(JsonNode value, String field) {
        return value.path(field).asText("");
    }

    private record Owner(long tenant, String factory, long actor, String account) {
    }
}
