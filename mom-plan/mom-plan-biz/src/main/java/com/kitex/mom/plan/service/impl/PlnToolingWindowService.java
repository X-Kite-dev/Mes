package com.kitex.mom.plan.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mdm.dto.MdmToolingAvailabilityQueryDTO;
import com.kitex.mom.mdm.dto.MdmToolingCandidateDTO;
import com.kitex.mom.mdm.feign.RemoteMdmToolingService;
import com.kitex.mom.plan.agent.service.PlanAgentActualScopeAccess;
import com.kitex.mom.plan.entity.PlnSchedulingOperationEntity;
import com.kitex.mom.plan.mapper.PlnSchedulingOperationMapper;
import com.kitex.mom.plan.service.PlnResourceLoadService;
import com.kitex.mom.plan.vo.PlnToolingWindowReview;
import com.kitex.mom.plan.vo.PlnToolingWindowReview.Focus;
import com.kitex.mom.plan.vo.PlnToolingWindowReview.Stop;
import com.kitex.mom.plan.vo.PlnToolingWindowReview.PreviousUse;
import com.kitex.mom.plan.vo.PlnToolingWindowReview.Summary;
import com.kitex.mom.plan.vo.PlnToolingWindowReview.Life;
import com.kitex.mom.plan.vo.PlnToolingWindowReview.Window;
import com.kitex.mom.tpm.dto.TpmDeviceAvailabilityQueryDTO;
import com.kitex.mom.tpm.feign.RemoteTpmDeviceAvailabilityService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.PriorityQueue;

/** 结合本方案原工序、全厂锁定工序和 MDM 停用时段，提供可回读的换装建议。 */
@Service
@Slf4j
@RequiredArgsConstructor
public class PlnToolingWindowService {
    private static final ObjectMapper SNAPSHOTS = new ObjectMapper()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

    private final PlanAgentActualScopeAccess scope;
    private final PlnSchedulingOperationMapper operations;
    private final PlnResourceLoadService capacity;
    private final RemoteMdmToolingService tooling;
    private final RemoteTpmDeviceAvailabilityService devices;

    /** 核对本租户工厂的指定实物，在未来、开工前七天内寻找指定分钟数的连续空档。 */
    public PlnToolingWindowReview review(Long taskId, Long operationId, String code, int minutes) {
        String factory = FactoryContextHolder.getFactoryCode();
        scope.require(factory, "read");
        if (!StringUtils.hasText(code) || minutes < 1 || minutes > 1440) {
            throw new CheckedException("请选择工装，换装时长须为 1 至 1440 分钟");
        }
        var row = operations.selectOne(new LambdaQueryWrapper<PlnSchedulingOperationEntity>()
                .eq(PlnSchedulingOperationEntity::getId, operationId)
                .eq(PlnSchedulingOperationEntity::getTaskId, taskId)
                .eq(PlnSchedulingOperationEntity::getTenantId, TenantContextHolder.getTenantId())
                .eq(PlnSchedulingOperationEntity::getFactoryCode, factory));
        if (row == null || !includes(row, code) || row.getScheduledStartTime() == null) {
            throw new CheckedException("当前方案中未找到使用该工装的已排工序");
        }
        JsonNode snapshot = snapshot(row.getToolingAllocationSnapshot());
        JsonNode selected = findSelected(snapshot, code);
        Life life = frozenLife(snapshot, selected, code);
        String routeId = row.getRouteId() == null ? null : row.getRouteId().toString();
        LocalDateTime deadline = row.getScheduledStartTime();
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime start = later(deadline.minusDays(7), now);
        if (!start.isBefore(deadline)) {
            return new PlnToolingWindowReview(code, routeId, row.getSourceRouteNodeCode(), deadline, life, null, null, null,
                    "排定开工时间已过", null, List.of(), List.of());
        }
        if (selected == null || !snapshot.path("verified").asBoolean()
                || !StringUtils.hasText(row.getSourceRouteNodeCode()) || !StringUtils.hasText(row.getRouteCode())
                || !selected.hasNonNull("requirementId")) {
            return new PlnToolingWindowReview(code, routeId, row.getSourceRouteNodeCode(), deadline, life, null, null, null,
                    "原排程缺少已核实的工艺节点或工装要求", null, List.of(), List.of());
        }

        String remaining = null;
        String currentUnit = null;
        String qualification = null;
        List<Window> slots = List.of();
        List<Stop> registered = List.of();
        PreviousUse previousUse = null;
        String reason;
        try {
            var candidate = currentCandidate(row, code, selected.path("requirementId").asText(), start, deadline);
            currentUnit = candidate.getLifeUnit();
            remaining = decimalText(candidate.getRemainingLife());
            // 原工装不能继续生产时仍可研判撤换时间；所列空档不确认替换实物的生产资格。
            qualification = currentLifeConcern(candidate, life);
            var bookings = bookings(row, code, start, deadline);
            previousUse = bookings.stream().filter(item -> includes(item, code))
                    .max(Comparator.comparing(PlnSchedulingOperationEntity::getScheduledEndTime)
                            .thenComparing(PlnSchedulingOperationEntity::getId))
                    .map(item -> new PreviousUse(item.getIssueNo(), item.getProcessName(), item.getScheduledEndTime()))
                    .orElse(null);
            List<Window> occupied = new ArrayList<>();
            bookings.forEach(item -> occupied.add(new Window(item.getScheduledStartTime(), item.getScheduledEndTime())));
            registered = addToolingStops(occupied, row, code, candidate);
            addDeviceStops(occupied, row, start, deadline);
            List<Window> shifts = capacity.verifiedWorkingWindows(start.toLocalDate(), deadline.toLocalDate());
            // 在其他计划最后一次使用实物后再撤换，避免空档虽足够却使后续原派工失去已分配工装。
            LocalDateTime released = previousUse == null ? start : later(start, previousUse.end());
            slots = openings(shifts, occupied, released, deadline, minutes);
            reason = slots.isEmpty() ? "开工前七天内没有符合时长的连续空档" : null;
        } catch (CheckedException ex) {
            reason = ex.getMessage();
        } catch (RuntimeException ex) {
            log.warn("读取工装换装依据失败，排产任务 {}，工序 {}", taskId, operationId, ex);
            reason = "工装或排程依据暂不可用，请重试";
        }
        return new PlnToolingWindowReview(code, routeId, row.getSourceRouteNodeCode(), deadline, life, remaining, currentUnit,
                qualification, reason, previousUse, registered, slots);
    }

    /** 台账低于本工序用量时提示确定缺口；余寿足够仍须在领用时核实其他占用。 */
    private static String currentLifeConcern(MdmToolingCandidateDTO candidate, Life frozen) {
        if (!Boolean.TRUE.equals(candidate.getQualified())) {
            return StringUtils.hasText(candidate.getQualificationReason())
                    ? candidate.getQualificationReason() : "工装当前资格待核";
        }
        if (!Objects.equals(candidate.getLifeUnit(), frozen.unit())) {
            return "寿命单位已变更，请核对工装档案";
        }
        if (candidate.getRemainingLife() != null && frozen.required() != null) {
            BigDecimal missing = new BigDecimal(frozen.required()).subtract(candidate.getRemainingLife());
            if (missing.signum() > 0) {
                return "当前台账余寿已不足以覆盖本工序用量";
            }
        }
        return null;
    }

    /** 精确匹配工艺要求、节点及原实物；工艺换版后不能借其他要求的候选替代原依据。 */
    private MdmToolingCandidateDTO currentCandidate(PlnSchedulingOperationEntity row, String code,
            String requirementId, LocalDateTime start, LocalDateTime end) {
        var query = new MdmToolingAvailabilityQueryDTO();
        query.setRouteCodes(List.of(row.getRouteCode()));
        query.setRouteNodeCodes(List.of(row.getSourceRouteNodeCode()));
        query.setToolingCodes(List.of(code));
        query.setStartTime(start);
        query.setEndTime(end);
        var result = tooling.availability(query);
        if (result == null || !result.isOk() || result.getData() == null) {
            throw new CheckedException("当前工装档案及停用时段暂不可用");
        }
        var matches = result.getData().stream().filter(item -> code.equals(item.getToolingCode())
                && row.getRouteCode().equals(item.getRouteCode())
                && row.getSourceRouteNodeCode().equals(item.getRouteNodeCode())
                && item.getRequirementId() != null && requirementId.equals(item.getRequirementId().toString())
                && item.getRequirementSnapshot() != null
                && Objects.equals(row.getTenantId(), item.getRequirementSnapshot().getTenantId())
                && Objects.equals(row.getFactoryCode(), item.getRequirementSnapshot().getFactoryCode())).toList();
        if (matches.size() != 1) {
            throw new CheckedException("原工艺要求与当前启用工装未能匹配");
        }
        return matches.get(0);
    }

    /** 计算时同样避让校准或维护到期生成的时段，仅展示有原记录号的实际登记。 */
    private List<Stop> addToolingStops(List<Window> occupied, PlnSchedulingOperationEntity row, String code,
            MdmToolingCandidateDTO candidate) {
        List<Stop> registered = new ArrayList<>();
        if (candidate.getUnavailableWindows() == null) {
            throw new CheckedException("工装停用时段待核");
        }
        for (var stop : candidate.getUnavailableWindows()) {
            if (stop == null || !code.equals(stop.getToolingCode()) || stop.getStartTime() == null
                    || stop.getEndTime() == null || !stop.getEndTime().isAfter(stop.getStartTime())) {
                throw new CheckedException("工装停用时段待核");
            }
            occupied.add(new Window(stop.getStartTime(), stop.getEndTime()));
            if (stop.getId() != null) {
                if (!Objects.equals(row.getTenantId(), stop.getTenantId())
                        || !Objects.equals(row.getFactoryCode(), stop.getFactoryCode())) {
                    throw new CheckedException("工装停用记录组织归属待核");
                }
                registered.add(new Stop(stop.getId().toString(), stop.getWindowType(), stop.getStartTime(), stop.getEndTime()));
            }
        }
        return registered.stream().sorted(Comparator.comparing(Stop::start).reversed()
                .thenComparing(Stop::recordId)).limit(3).toList();
    }

    /** 对有指定设备的排程，从 TPM 原接口读取停机；开放停机在本次查询内始终占用。 */
    private void addDeviceStops(List<Window> occupied, PlnSchedulingOperationEntity row, LocalDateTime start, LocalDateTime end) {
        if (!StringUtils.hasText(row.getDeviceCode())) {
            return;
        }
        var query = new TpmDeviceAvailabilityQueryDTO();
        query.setDeviceCodes(List.of(row.getDeviceCode()));
        query.setStartTime(start);
        query.setEndTime(end);
        var response = devices.unavailableWindows(query);
        if (response == null || !response.isOk() || response.getData() == null) {
            throw new CheckedException("设备停机时段暂不可核对");
        }
        for (var stop : response.getData()) {
            if (stop == null || !row.getDeviceCode().equals(stop.getDeviceCode())
                    || !row.getFactoryCode().equals(stop.getFactoryCode()) || stop.getStartTime() == null
                    || (stop.getEndTime() == null && !Boolean.TRUE.equals(stop.getOpenEnded()))
                    || (stop.getEndTime() != null && !stop.getEndTime().isAfter(stop.getStartTime()))) {
                throw new CheckedException("设备停机时段待核");
            }
            occupied.add(new Window(stop.getStartTime(), stop.getEndTime() == null ? end : stop.getEndTime()));
        }
    }

    /** 本方案及已锁定计划共同占用实物和安装位置，其他试算方案互斥，不参与扣减。 */
    private List<PlnSchedulingOperationEntity> bookings(PlnSchedulingOperationEntity row, String code,
            LocalDateTime start, LocalDateTime end) {
        var bookings = operations.selectList(new LambdaQueryWrapper<PlnSchedulingOperationEntity>()
                .select(PlnSchedulingOperationEntity::getId, PlnSchedulingOperationEntity::getIssueNo,
                        PlnSchedulingOperationEntity::getProcessName, PlnSchedulingOperationEntity::getToolingCodes,
                        PlnSchedulingOperationEntity::getScheduledStartTime,
                        PlnSchedulingOperationEntity::getScheduledEndTime, PlnSchedulingOperationEntity::getDeviceCode,
                        PlnSchedulingOperationEntity::getResourceType, PlnSchedulingOperationEntity::getResourceCode,
                        PlnSchedulingOperationEntity::getResourceSlotNo, PlnSchedulingOperationEntity::getResourceGroupCode,
                        PlnSchedulingOperationEntity::getResourceGroupSlotNo)
                .eq(PlnSchedulingOperationEntity::getTenantId, row.getTenantId())
                .eq(PlnSchedulingOperationEntity::getFactoryCode, row.getFactoryCode())
                .and(w -> w.eq(PlnSchedulingOperationEntity::getTaskId, row.getTaskId())
                        .or().eq(PlnSchedulingOperationEntity::getLockStatus, true))
                .and(w -> {
                    // 先在库中缩小到实物或安装位置，逗号集合及槽位在下方再精确比对。
                    w.like(PlnSchedulingOperationEntity::getToolingCodes, code);
                    if (StringUtils.hasText(row.getDeviceCode())) {
                        w.or().eq(PlnSchedulingOperationEntity::getDeviceCode, row.getDeviceCode());
                    }
                    if (StringUtils.hasText(row.getResourceCode())) {
                        w.or().eq(PlnSchedulingOperationEntity::getResourceCode, row.getResourceCode());
                    }
                    if (StringUtils.hasText(row.getResourceGroupCode())) {
                        w.or().eq(PlnSchedulingOperationEntity::getResourceGroupCode, row.getResourceGroupCode());
                    }
                })
                .lt(PlnSchedulingOperationEntity::getScheduledStartTime, end)
                .gt(PlnSchedulingOperationEntity::getScheduledEndTime, start));
        return bookings.stream().filter(item -> includes(item, code) || sameMount(row, item)).toList();
    }

    /** 同设备、同工位槽或同资源组槽均会占用安装位置。旧工位未标槽号时沿用 APS 的首槽。 */
    static boolean sameMount(PlnSchedulingOperationEntity source, PlnSchedulingOperationEntity other) {
        if (StringUtils.hasText(source.getDeviceCode()) && source.getDeviceCode().equals(other.getDeviceCode())) {
            return true;
        }
        if (StringUtils.hasText(source.getResourceGroupCode()) && source.getResourceGroupSlotNo() != null
                && source.getResourceGroupCode().equals(other.getResourceGroupCode())
                && source.getResourceGroupSlotNo().equals(other.getResourceGroupSlotNo())) {
            return true;
        }
        if (!StringUtils.hasText(source.getResourceCode()) || !StringUtils.hasText(source.getResourceType())
                || !source.getResourceType().equals(other.getResourceType())
                || !source.getResourceCode().equals(other.getResourceCode())) {
            return false;
        }
        if ("STATION".equalsIgnoreCase(source.getResourceType())) {
            return Objects.requireNonNullElse(source.getResourceSlotNo(), 1)
                    .equals(Objects.requireNonNullElse(other.getResourceSlotNo(), 1));
        }
        return Objects.equals(source.getResourceSlotNo(), other.getResourceSlotNo());
    }

    /** 从原候选已读工序汇总，避免方案比较逐实物跨服务查询或用今天的余寿重写原决策。 */
    static Summary summarize(List<PlnSchedulingOperationEntity> operations) {
        Comparator<Focus> order = Comparator.comparingInt((Focus row) -> priority(row.state()))
                .thenComparing(Focus::scheduledStart, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(Focus::operationId).thenComparing(Focus::toolingCode);
        PriorityQueue<Focus> focus = new PriorityQueue<>(order.reversed());
        int total = 0;
        int attention = 0;
        int unknown = 0;
        for (var op : operations) {
            if (op.getId() == null || !StringUtils.hasText(op.getToolingCodes())) {
                continue;
            }
            JsonNode frozen = snapshot(op.getToolingAllocationSnapshot());
            for (String code : Arrays.stream(op.getToolingCodes().split(",")).map(String::trim)
                    .filter(StringUtils::hasText).distinct().toList()) {
                Life life = frozenLife(frozen, findSelected(frozen, code), code);
                total++;
                if ("UNKNOWN".equals(life.state())) {
                    unknown++;
                } else if (priority(life.state()) < 2) {
                    attention++;
                }
                focus.add(new Focus(op.getId().toString(), op.getIssueNo(), op.getProcessName(), code,
                        op.getScheduledStartTime(), life.state(), life.remainingAfter(), life.unit()));
                if (focus.size() > 6) {
                    focus.remove();
                }
            }
        }
        return new Summary(total, attention, unknown, focus.stream().sorted(order).toList());
    }

    private static int priority(String state) {
        return switch (state) {
            case "SHORT", "EXHAUSTED" -> 0;
            case "WARNING" -> 1;
            case "UNKNOWN" -> 2;
            default -> 3;
        };
    }

    private static boolean includes(PlnSchedulingOperationEntity row, String code) {
        return row.getToolingCodes() != null && Arrays.stream(row.getToolingCodes().split(","))
                .map(String::trim).anyMatch(code::equals);
    }

    private static JsonNode snapshot(String value) {
        try {
            if (StringUtils.hasText(value)) {
                JsonNode node = SNAPSHOTS.readTree(value);
                if (node != null && node.isObject()) {
                    return node;
                }
            }
        } catch (JsonProcessingException ignored) {
            // 历史版本缺失或不完整时仅返回能核对的取值。
        }
        return SNAPSHOTS.createObjectNode();
    }

    private static JsonNode findSelected(JsonNode snapshot, String code) {
        for (JsonNode item : snapshot.path("selected")) {
            if (code.equals(item.path("toolingCode").asText())) {
                return item;
            }
        }
        return null;
    }

    /** 旧快照缺少已预占量时保留未知，不能按零处理。 */
    static Life frozenLife(JsonNode snapshot, JsonNode selected, String code) {
        JsonNode item = selected == null ? SNAPSHOTS.createObjectNode() : selected;
        BigDecimal remaining = decimal(item.path("remainingLife"));
        BigDecimal prior = decimal(snapshot.path("reservedBefore").path(code));
        BigDecimal required = decimal(snapshot.path("lifeUsage").path(code));
        BigDecimal warning = decimal(item.path("warningRemainingLife"));
        BigDecimal after = null;
        String state = "UNKNOWN";
        if (snapshot.path("verified").asBoolean() && remaining != null && prior != null && required != null
                && prior.signum() >= 0 && required.signum() >= 0) {
            after = remaining.subtract(prior).subtract(required);
            if (after.signum() < 0) {
                state = "SHORT";
            } else if (after.signum() == 0) {
                state = "EXHAUSTED";
            } else if (warning != null && after.compareTo(warning) <= 0) {
                state = "WARNING";
            } else {
                state = "AVAILABLE";
            }
        }
        if (snapshot.path("verified").asBoolean() && item.path("remainingLife").isNull() && required != null) {
            state = "UNLIMITED";
        }
        return new Life(item.path("lifeUnit").asText(null), item.path("requirementSnapshot").path("usageMode").asText(null),
                decimalText(remaining), decimalText(prior), decimalText(required), decimalText(after), decimalText(warning), state);
    }

    private static BigDecimal decimal(JsonNode node) {
        if (!node.isNumber() && !node.isTextual()) {
            return null;
        }
        try {
            return new BigDecimal(node.asText());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String decimalText(BigDecimal value) {
        return value == null ? null : value.stripTrailingZeros().toPlainString();
    }

    /** 在连续班次里减去所有占用，按离计划开工最近排序；每个空档只报一个完整时段。 */
    static List<Window> openings(List<Window> shifts, List<Window> occupied, LocalDateTime start,
            LocalDateTime deadline, int minutes) {
        List<Window> sorted = occupied.stream().sorted(Comparator.comparing(Window::start)).toList();
        List<Window> result = new ArrayList<>();
        for (Window shift : shifts) {
            LocalDateTime cursor = later(shift.start(), start);
            LocalDateTime limit = earlier(shift.end(), deadline);
            for (Window stop : sorted) {
                if (!stop.start().isBefore(limit) || !cursor.isBefore(limit)) {
                    break;
                }
                if (stop.end().isAfter(cursor)) {
                    addOpening(result, cursor, stop.start(), minutes);
                    cursor = later(cursor, stop.end());
                }
            }
            addOpening(result, cursor, limit, minutes);
        }
        return result.stream().sorted(Comparator.comparing(Window::end).reversed()).limit(3).toList();
    }

    private static void addOpening(List<Window> result, LocalDateTime start, LocalDateTime end, int minutes) {
        LocalDateTime finish = end.truncatedTo(ChronoUnit.MINUTES);
        LocalDateTime begin = finish.minusMinutes(minutes);
        if (!begin.isBefore(start)) {
            result.add(new Window(begin, finish));
        }
    }

    private static LocalDateTime earlier(LocalDateTime left, LocalDateTime right) {
        return left.isBefore(right) ? left : right;
    }

    private static LocalDateTime later(LocalDateTime left, LocalDateTime right) {
        return left.isAfter(right) ? left : right;
    }
}
