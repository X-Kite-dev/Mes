package com.kitex.mom.mdm.service.impl;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 同一组织的换算维护与物料计量变更共用原换算事务锁，避免校验和保存相互穿越。 */
@Component
@RequiredArgsConstructor
class MdmUnitMaintenanceLock {

    private final JdbcTemplate jdbc;

    /** 在调用方的写事务中获取锁，提交或回滚时由 PostgreSQL 释放。 */
    void acquire() {
        Long tenant = TenantContextHolder.getTenantId();
        String factory = FactoryContextHolder.getFactoryCode();
        if (tenant == null || tenant <= 0 || factory == null || factory.isBlank()
                || Boolean.TRUE.equals(TenantContextHolder.getTenantSkip())
                || Boolean.TRUE.equals(FactoryContextHolder.getFactorySkip())) {
            throw new CheckedException("单位维护需要明确租户和实际工厂");
        }
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",
                "MDM_UNIT:" + tenant + ":" + factory);
    }
}
