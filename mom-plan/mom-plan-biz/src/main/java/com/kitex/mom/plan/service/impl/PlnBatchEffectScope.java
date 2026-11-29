package com.kitex.mom.plan.service.impl;

import cn.hutool.core.util.StrUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.plan.entity.PlnSchedulingOperationEntity;
import com.kitex.mom.plan.entity.PlnSchedulingTaskDetailEntity;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

/** 正式拆合批回评的发布范围。工序按批次计一次，来源计划按精确分配份额核对。 */
final class PlnBatchEffectScope {
    static final String VERSION = "FROZEN_BATCH_NODE_V3";

    /**
     * @param issueId 来源主键文本
     * @param issueNo 来源计划号
     * @param allocated 本批分配量，使用工单物料单位
     */
    record Share(String issueId, String issueNo, BigDecimal allocated) {
    }

    /**
     * @param quantity 来源计划总需求量，使用工单物料单位
     * @param due 发布时的需求日期，可空
     */
    record Demand(BigDecimal quantity, LocalDate due) {
    }

    /**
     * @param id 原发布批次主键文本
     * @param number 执行批号
     * @param type SINGLE、SPLIT 或 MERGED
     * @param primaryIssue 建单使用的主计划号
     * @param product 工单物料编码
     * @param quantity 本批工序应产量
     * @param shares 同一物理批次的完整来源份额，按原分配顺序保存
     */
    record Batch(String id, String number, String type, String primaryIssue, String product,
                 BigDecimal quantity, List<Share> shares) {
    }

    final Map<String, Batch> batches = new LinkedHashMap<>();
    final Map<String, Demand> demands = new LinkedHashMap<>();

    /**
     * 从正式排程工序携带的不可变快照恢复批次，核对每个批次及每张来源计划的数量守恒。
     * 仅用于新建拆合批回评及该协议重采。V1/V2 继续使用原指纹。
     */
    PlnBatchEffectScope(List<PlnSchedulingOperationEntity> operations, List<PlnSchedulingTaskDetailEntity> details,
                        Long taskId, String factory, ObjectMapper json) {
        Map<String, PlnSchedulingTaskDetailEntity> detailByNo = new LinkedHashMap<>();
        Set<Long> issueIds = new HashSet<>();
        for (var detail : details) {
            check(Objects.equals(taskId, detail.getTaskId()) && Objects.equals(factory, detail.getFactoryCode())
                            && detail.getIssueId() != null && issueIds.add(detail.getIssueId())
                            && StrUtil.isNotBlank(detail.getIssueNo()) && detail.getNum() != null
                            && detail.getNum().signum() > 0 && detailByNo.putIfAbsent(detail.getIssueNo(), detail) == null,
                    "冻结候选的来源计划、组织或需求量缺失或重复");
            demands.put(detail.getIssueNo(), new Demand(detail.getNum(), detail.getDemandTime()));
        }
        Map<String, BigDecimal> totals = new HashMap<>();
        Set<Long> operationIds = new HashSet<>();
        Map<String, String> rawByBatch = new HashMap<>();
        Set<String> batchIds = new HashSet<>();
        for (var op : operations) {
            String number = op.getSchedulingBatchNo();
            check(op.getId() != null && operationIds.add(op.getId()) && op.getOperationSeq() != null
                            && Objects.equals(taskId, op.getTaskId()) && Objects.equals(factory, op.getFactoryCode())
                            && op.getSchedulingBatchId() != null && StrUtil.isNotBlank(number)
                            && op.getSchedulingBatchType() != null
                            && Set.of("SPLIT", "MERGED", "SINGLE").contains(op.getSchedulingBatchType())
                            && op.getPlannedQuantity() != null && op.getPlannedQuantity().signum() > 0
                            && StrUtil.isNotBlank(op.getBatchAllocationSnapshot()),
                    "冻结排程工序缺少批次、顺序、组织或分配快照");
            var existing = batches.get(number);
            if (existing != null) {
                check(existing.id().equals(op.getSchedulingBatchId().toString())
                                && existing.type().equals(op.getSchedulingBatchType())
                                && existing.primaryIssue().equals(op.getIssueNo()) && existing.product().equals(op.getProductCode())
                                && existing.shares().get(0).issueId().equals(String.valueOf(op.getIssueId()))
                                && existing.quantity().compareTo(op.getPlannedQuantity()) == 0
                                && rawByBatch.get(number).equals(op.getBatchAllocationSnapshot()),
                        "批次 " + number + " 的工序未采用同一来源或数量");
                continue;
            }
            List<Share> shares = shares(op, detailByNo, json);
            check(batchIds.add(op.getSchedulingBatchId().toString()), "同一冻结批次主键对应多个批号");
            batches.put(number, new Batch(op.getSchedulingBatchId().toString(), number, op.getSchedulingBatchType(),
                    op.getIssueNo(), op.getProductCode(), op.getPlannedQuantity(), shares));
            rawByBatch.put(number, op.getBatchAllocationSnapshot());
            shares.forEach(share -> totals.merge(share.issueNo(), share.allocated(), BigDecimal::add));
        }
        for (var entry : demands.entrySet()) {
            var assigned = totals.get(entry.getKey());
            check(assigned != null && assigned.compareTo(entry.getValue().quantity()) == 0,
                    "计划 " + entry.getKey() + " 的冻结批次分配合计与计划量不符");
        }
    }

    /** 逐项核对 APS 创建批次时冻结的主键、序号和十进制量，首个来源是原主计划。 */
    private List<Share> shares(PlnSchedulingOperationEntity op, Map<String, PlnSchedulingTaskDetailEntity> details,
                               ObjectMapper mapper) {
        JsonNode rows;
        try {
            // 默认树解析会把小数读成 double；分配量必须按原十进制值核对。
            rows = mapper.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                    .readTree(op.getBatchAllocationSnapshot());
        } catch (java.io.IOException ex) {
            throw new CheckedException("冻结批次分配快照不可解析", ex);
        }
        check(rows != null && rows.isArray() && !rows.isEmpty(), "冻结批次缺少来源分配行");
        List<Share> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        BigDecimal total = BigDecimal.ZERO;
        for (JsonNode row : rows) {
            String no = row.path("issueNo").asText();
            var detail = details.get(no);
            String id = row.path("issueId").asText();
            check(detail != null && seen.add(no) && detail.getIssueId().toString().equals(id)
                            && op.getTaskId().toString().equals(row.path("taskId").asText())
                            && op.getSchedulingBatchNo().equals(row.path("batchNo").asText())
                            && String.valueOf(result.size() + 1).equals(row.path("allocationSeq").asText())
                            && Objects.equals(op.getFactoryCode(), row.path("factoryCode").asText())
                            && StrUtil.isNotBlank(op.getProductCode()) && op.getProductCode().equals(detail.getProductCode())
                            && op.getProductCode().equals(row.path("productCode").asText()),
                    "批次 " + op.getSchedulingBatchNo() + " 的来源身份与冻结计划不符");
            BigDecimal amount = quantity(row.path("allocatedQuantity").asText());
            check(amount.signum() > 0 && quantity(row.path("issueQuantitySnapshot").asText()).compareTo(detail.getNum()) == 0,
                    "冻结来源计划量或分配量不符");
            result.add(new Share(id, no, amount));
            total = total.add(amount);
        }
        check(total.compareTo(op.getPlannedQuantity()) == 0 && result.get(0).issueNo().equals(op.getIssueNo())
                        && result.get(0).issueId().equals(String.valueOf(op.getIssueId()))
                        && ("MERGED".equals(op.getSchedulingBatchType()) == (result.size() > 1)),
                "批次主计划、批次形态或工序数量与分配快照不符");
        return List.copyOf(result);
    }

    static BigDecimal quantity(String text) {
        try {
            return new BigDecimal(text);
        } catch (NumberFormatException | NullPointerException ex) {
            throw new CheckedException("来源数量缺失或无法按十进制读取");
        }
    }

    static void check(boolean valid, String message) {
        if (!valid) {
            throw new CheckedException(message);
        }
    }
}
