package com.kitex.mom.mes.mapper;

import com.kitex.common.data.datascope.MomBaseMapper;
import com.kitex.mom.mes.entity.MesReportReverseRequestEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.ResultType;

/** 报工纠正申请及同一原命令的事务互斥。 */
@Mapper
public interface MesReportReverseRequestMapper extends MomBaseMapper<MesReportReverseRequestEntity> {
    /** 按原键串行化重试，显式文本类型兼容 PostgreSQL 未指定字符串类型的连接。 */
    @ResultType(Integer.class)
    @Select("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended('MES_REPORT_REVERSE:' || CAST(#{key} AS text), 0))")
    void lockKey(@Param("key") String key);
}
