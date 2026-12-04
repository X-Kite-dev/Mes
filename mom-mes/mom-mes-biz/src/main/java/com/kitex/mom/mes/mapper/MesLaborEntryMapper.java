package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.kitex.mom.mes.entity.MesLaborEntry;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface MesLaborEntryMapper extends BaseMapper<MesLaborEntry> {
    /** 查询准备段校验是否可供按旧口径读取的业务使用。 */
    @Select("SELECT to_regprocedure('mom_mes.labor_setup_eligible_515(bigint)') IS NOT NULL")
    boolean preparationLedgerExists();

    @Select("SELECT pg_advisory_xact_lock(hashtextextended(#{key},0))")
    void lockKey(@Param("key") String key);
}
