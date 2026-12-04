package com.kitex.mom.mes.mapper;

import com.kitex.common.data.datascope.MomBaseMapper;
import com.kitex.mom.mes.entity.MesAndonExceptionTypeEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 安灯异常类型的持久化及同组织编码写入串行化。 */
@Mapper
public interface MesAndonExceptionTypeMapper extends MomBaseMapper<MesAndonExceptionTypeEntity> {

    /** 锁住当前工厂的一个异常编码，防止并发新增或改码制造重复。 */
    @Select("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(#{key}, 0))")
    int lockTypeCode(@Param("key") String key);
}
