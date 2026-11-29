package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.kitex.mom.mes.entity.MesWrapOperationEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 包装拆箱和重组回执及原请求互斥。 */
@Mapper
public interface MesWrapOperationMapper extends BaseMapper<MesWrapOperationEntity> {
    /** 同租户同一拆箱或重组原号串行读取回执，重试不会重复释放或转移实物。 */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("""
            SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(
                'MES_WRAP_OPERATION:' || CAST(#{tenant} AS text) || ':' || CAST(#{request} AS text), 0))
            """)
    Integer lockOperation(@Param("tenant") Long tenant, @Param("request") String request);
}
