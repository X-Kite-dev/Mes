package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 转换放行供料的永久原号和正式库存来源，SQL均按真实组织精确限定。 */
@Mapper
@InterceptorIgnore(dataPermission = "true", tenantLine = "true")
public interface MesTransformReleaseSupplyMapper {

    /** Java先部署时先检查目录，避免把未升级显示成原号不存在。 */
    @Select("SELECT to_regprocedure('mom_mes.transform_release_supply_ready_485()') IS NOT NULL")
    Boolean installed();

    @Select("SELECT mom_mes.transform_release_supply_ready_485()")
    Boolean ready();

    @Select("SELECT mom_mes.read_transform_ng_released_origin_485(#{tenant},#{factory},#{stock})::text")
    String origin(@Param("tenant") long tenant, @Param("factory") String factory, @Param("stock") long stock);

    @Select("SELECT pg_try_advisory_xact_lock(hashtextextended(#{key},0))")
    Boolean lock(@Param("key") String key);

    @Select("""
            SELECT mom_mes.read_transform_release_supply_485(#{tenant},#{factory},#{request},#{actor})::text
            """)
    String original(@Param("tenant") long tenant, @Param("factory") String factory,
                    @Param("request") String request, @Param("actor") long actor);

    @Select("""
            SELECT mom_mes.begin_transform_release_supply_485(#{id},#{tenant},#{factory},#{actor},#{account},#{raw})
            """)
    Boolean begin(@Param("id") long id, @Param("tenant") long tenant, @Param("factory") String factory,
                  @Param("actor") long actor, @Param("account") String account, @Param("raw") String raw);

    @Select("""
            SELECT mom_mes.finish_transform_release_supply_485(#{id},#{tenant},#{factory},#{actor},
                #{feed},#{flow})::text
            """)
    String finish(@Param("id") long id, @Param("tenant") long tenant, @Param("factory") String factory,
                  @Param("actor") long actor, @Param("feed") long feed, @Param("flow") long flow);
}
