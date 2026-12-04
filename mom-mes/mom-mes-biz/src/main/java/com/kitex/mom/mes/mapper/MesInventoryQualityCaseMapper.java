package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.kitex.mom.mes.entity.MesInventoryQualityCaseEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface MesInventoryQualityCaseMapper extends BaseMapper<MesInventoryQualityCaseEntity> {

    /** 只有实际转换案件查询新目录字段，旧案件继续沿原实体查询。 */
    @Select("""
            SELECT c.physical_transform_output_id
            FROM mom_mes.mes_inventory_quality_case c
            WHERE c.id = #{caseId} AND c.tenant_id = #{tenant} AND c.factory_code = #{factory}
                AND c.origin_type = 'TRANSFORM_NG' AND c.del_flag = '0'
            """)
    Long transformOutputId(@Param("tenant") long tenant, @Param("factory") String factory,
                           @Param("caseId") long caseId);
}
