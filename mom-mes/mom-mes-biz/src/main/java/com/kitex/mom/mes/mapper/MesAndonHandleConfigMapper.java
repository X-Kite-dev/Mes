package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.common.data.datascope.MomBaseMapper;
import com.kitex.mom.mes.entity.MesAndonHandleConfigEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface MesAndonHandleConfigMapper extends MomBaseMapper<MesAndonHandleConfigEntity> {

    /** 人员明细只存租户和流程编码，此检查确认该关联在租户内唯一。 */
    @InterceptorIgnore(dataPermission = "true")
    @Select("""
            SELECT count(*) FROM mom_mes.mes_andon_handle_config
            WHERE tenant_id = #{tenant} AND code = #{code} AND del_flag = '0'
            """)
    long countStaffOwners(@Param("tenant") Long tenant, @Param("code") String code);
}
