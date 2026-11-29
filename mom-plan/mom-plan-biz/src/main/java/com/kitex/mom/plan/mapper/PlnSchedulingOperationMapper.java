package com.kitex.mom.plan.mapper;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.kitex.mom.plan.entity.PlnSchedulingOperationEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;

@Mapper
public interface PlnSchedulingOperationMapper extends BaseMapper<PlnSchedulingOperationEntity> {

    /**
     * 正式确认时按资源串行化校验与锁定，避免两个并发任务同时看见“资源空闲”后重复占用。
     * PostgreSQL事务级咨询锁会在当前事务提交或回滚时自动释放。
     */
    @Select("SELECT 1 FROM pg_advisory_xact_lock(hashtext(#{resourceKey}))")
    Integer acquireResourceTransactionLock(@Param("resourceKey") String resourceKey);

    /**
     * 按原工序、租户和工厂写入已确认的资源与时段。恢复为未分配时必须显式写入空值。
     * 缺料重排另带冻结的齐料依据，资源重排沿用原物料依据。
     */
    static LambdaUpdateWrapper<PlnSchedulingOperationEntity> formalSchedule(
            PlnSchedulingOperationEntity row, Long tenantId, String operator) {
        return new LambdaUpdateWrapper<PlnSchedulingOperationEntity>()
                .eq(PlnSchedulingOperationEntity::getId, row.getId())
                .eq(PlnSchedulingOperationEntity::getTenantId, tenantId)
                .eq(PlnSchedulingOperationEntity::getFactoryCode, row.getFactoryCode())
                .set(PlnSchedulingOperationEntity::getResourceType, row.getResourceType())
                .set(PlnSchedulingOperationEntity::getResourceCode, row.getResourceCode())
                .set(PlnSchedulingOperationEntity::getResourceName, row.getResourceName())
                .set(PlnSchedulingOperationEntity::getResourceSlotNo, row.getResourceSlotNo())
                .set(PlnSchedulingOperationEntity::getResourceGroupCode, row.getResourceGroupCode())
                .set(PlnSchedulingOperationEntity::getResourceGroupName, row.getResourceGroupName())
                .set(PlnSchedulingOperationEntity::getResourceGroupCapacity, row.getResourceGroupCapacity())
                .set(PlnSchedulingOperationEntity::getResourceGroupSlotNo, row.getResourceGroupSlotNo())
                .set(PlnSchedulingOperationEntity::getCandidateResourceSnapshot, row.getCandidateResourceSnapshot())
                .set(PlnSchedulingOperationEntity::getDeviceCode, row.getDeviceCode())
                .set(PlnSchedulingOperationEntity::getDeviceName, row.getDeviceName())
                .set(PlnSchedulingOperationEntity::getDeviceAvailabilitySnapshot, row.getDeviceAvailabilitySnapshot())
                .set(PlnSchedulingOperationEntity::getEmployeeCode, row.getEmployeeCode())
                .set(PlnSchedulingOperationEntity::getEmployeeName, row.getEmployeeName())
                .set(PlnSchedulingOperationEntity::getWorkforceAvailabilitySnapshot, row.getWorkforceAvailabilitySnapshot())
                .set(PlnSchedulingOperationEntity::getToolingCodes, row.getToolingCodes())
                .set(PlnSchedulingOperationEntity::getToolingNames, row.getToolingNames())
                .set(PlnSchedulingOperationEntity::getToolingAllocationSnapshot, row.getToolingAllocationSnapshot())
                .set(PlnSchedulingOperationEntity::getToolingLifeUsageSnapshot, row.getToolingLifeUsageSnapshot())
                .set(PlnSchedulingOperationEntity::getScheduledStartTime, row.getScheduledStartTime())
                .set(PlnSchedulingOperationEntity::getScheduledEndTime, row.getScheduledEndTime())
                .set(PlnSchedulingOperationEntity::getTransferReadyTime, row.getTransferReadyTime())
                .set(PlnSchedulingOperationEntity::getScheduleStatus, row.getScheduleStatus())
                .set(PlnSchedulingOperationEntity::getHardBlocked, row.getHardBlocked())
                .set(PlnSchedulingOperationEntity::getConstraintSummary, row.getConstraintSummary())
                .set(PlnSchedulingOperationEntity::getSourceSnapshot, row.getSourceSnapshot())
                .set(PlnSchedulingOperationEntity::getUpdateBy, operator)
                .set(PlnSchedulingOperationEntity::getUpdateTime, LocalDateTime.now());
    }
}
