package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.dto.MesShortageBatchDTO;
import com.kitex.mom.mes.entity.MesApsBatchAllocationEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.mapper.MesApsBatchAllocationMapper;
import com.kitex.mom.mes.mapper.MesTaskMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;

/** 按原接单协议定位一张物理工单。合批的任一来源均须核全批份额，不能仅比较工单主计划号。 */
@Service
@RequiredArgsConstructor
class MesShortageBatchOrders {
    private final MesTaskMapper tasks;
    private final MesApsBatchAllocationMapper allocations;

    /**
     * 读取所选批的真实接单。写入时在同一事务内先锁工单再锁来源账，
     * 查无工单且没有残余分配时返回空集合，身份、数量或组织冲突均须核对原单。
     */
    List<MesTaskEntity> find(String planNo, String factory, MesShortageBatchDTO batch, boolean lock) {
        Long tenant = TenantContextHolder.getTenantId();
        require(tenant != null && tenant > 0 && !TenantContextHolder.getTenantSkip()
                        && !Boolean.TRUE.equals(FactoryContextHolder.getFactorySkip())
                        && StrUtil.isNotBlank(factory) && Objects.equals(factory, FactoryContextHolder.getFactoryCode()),
                "须在登录租户的实际工厂内读取批次");
        require(batch != null && batch.getBatchId() != null && batch.getBatchId() > 0
                        && batch.getTaskId() != null && batch.getTaskId() > 0 && StrUtil.isNotBlank(batch.getBatchNo())
                        && StrUtil.isNotBlank(planNo) && batch.getSources() != null
                        && batch.getSources().stream().allMatch(Objects::nonNull)
                        && batch.getSources().stream().anyMatch(row -> planNo.equals(row.getIssueNo())),
                "所选计划不是执行批次的有效来源");
        String request = "PLAN_APS_BATCH:" + batch.getBatchId();
        var orderQuery = new LambdaQueryWrapper<MesTaskEntity>()
                .eq(MesTaskEntity::getTenantId, tenant).eq(MesTaskEntity::getFactoryCode, factory)
                .and(q -> q.eq(MesTaskEntity::getApsBatchId, batch.getBatchId()).or().eq(MesTaskEntity::getSourceRequestId, request))
                .orderByAsc(MesTaskEntity::getId);
        if (lock) {
            orderQuery.last("FOR UPDATE");
        }
        var orders = tasks.selectList(orderQuery);
        require(orders.size() <= 1, "执行批号及永久接单号指向多张工单");
        var task = orders.isEmpty() ? null : orders.get(0);
        var shareQuery = new LambdaQueryWrapper<MesApsBatchAllocationEntity>()
                .eq(MesApsBatchAllocationEntity::getTenantId, tenant).eq(MesApsBatchAllocationEntity::getFactoryCode, factory)
                .and(q -> {
                    q.eq(MesApsBatchAllocationEntity::getApsBatchId, batch.getBatchId());
                    if (task != null) {
                        q.or().eq(MesApsBatchAllocationEntity::getMesTaskId, task.getId());
                    }
                }).orderByAsc(MesApsBatchAllocationEntity::getAllocationSeq).orderByAsc(MesApsBatchAllocationEntity::getId);
        if (lock) {
            shareQuery.last("FOR UPDATE");
        }
        var shares = allocations.selectList(shareQuery);
        if (task == null) {
            require(shares.isEmpty(), "原批次分配存在，所指物理工单缺失");
            return List.of();
        }
        require(request.equals(task.getSourceRequestId()) && Objects.equals(batch.getTaskId(), task.getApsTaskId())
                        && Objects.equals(batch.getBatchId(), task.getApsBatchId()) && batch.getBatchNo().equals(task.getApsBatchNo())
                        && Objects.equals(batch.getBatchType(), task.getApsBatchType())
                        && Objects.equals(batch.getPrimaryIssueNo(), task.getPlanNo())
                        && Objects.equals(batch.getSourceFingerprint(), task.getApsBatchFingerprint())
                        && task.getNoticeNum() != null && task.getNoticeNum().stripTrailingZeros().toPlainString().equals(batch.getQuantity()),
                "MES原接单的主计划、批次、整批数量或来源指纹与APS不符");
        require(StrUtil.isNotBlank(task.getCode()) && tasks.selectCount(new LambdaQueryWrapper<MesTaskEntity>()
                .eq(MesTaskEntity::getTenantId, tenant).eq(MesTaskEntity::getFactoryCode, factory)
                .eq(MesTaskEntity::getCode, task.getCode())) == 1, "当前工厂的实际工单号不唯一");
        String gap = MesPlanExecutionEvidenceServiceImpl.batchSourceGap(task, shares);
        require(gap == null, gap);
        for (int index = 0; index < shares.size(); index++) {
            require(Objects.equals(index + 1, shares.get(index).getAllocationSeq()), "MES来源份额的原顺序不完整");
        }
        var actual = shares.stream().map(row -> new MesShortageBatchDTO.Share().setIssueId(row.getIssueId())
                .setIssueNo(row.getIssueNo()).setQuantity(row.getAllocatedQuantity().stripTrailingZeros().toPlainString())).toList();
        require(shares.stream().allMatch(row -> task.getId().equals(row.getMesTaskId()))
                && actual.equals(batch.getSources()), "APS与MES原批次来源计划、顺序或分配数量不符");
        return orders;
    }

    private static void require(boolean ok, String reason) {
        if (!ok) {
            throw new CheckedException(reason);
        }
    }
}
