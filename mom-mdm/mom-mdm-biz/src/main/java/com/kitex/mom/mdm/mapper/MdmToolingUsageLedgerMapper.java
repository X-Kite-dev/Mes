package com.kitex.mom.mdm.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.kitex.mom.mdm.entity.MdmToolingUsageLedgerEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 工装寿命原始扣减流水及同一工厂业务请求的事务锁。 */
@Mapper
public interface MdmToolingUsageLedgerMapper extends BaseMapper<MdmToolingUsageLedgerEntity> {

    /** 同号首笔与重试先串行，再在 READ COMMITTED 下读取已提交的整套工装。 */
    @Select("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended("
            + "concat('MDM_TOOLING_LIFE:', CAST(#{tenant} AS bigint), ':', length(CAST(#{factory} AS text)), "
            + "':', CAST(#{factory} AS text), ':', CAST(#{requestId} AS text)), 0))")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    int lockConsumption(@Param("tenant") Long tenant, @Param("factory") String factory,
            @Param("requestId") String requestId);
}
