package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.kitex.mom.mes.entity.MesChangeoverAttributionEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

/**
 * 已完成换型工序归属案件；原证据不覆盖，错误归属经独立撤销案件解除的持久映射，不暴露通用修改接口。
 */
@Mapper
public interface MesChangeoverAttributionMapper extends BaseMapper<MesChangeoverAttributionEntity> {

    /** 现有换型归属、计时和设备回执及其约束须已安装，便于旧部署仍核对工装领用。 */
    @Select("""
            SELECT to_regclass('mom_mes.mes_changeover_attribution') IS NOT NULL
               AND to_regclass('mom_mes.mes_changeover_attribution_operation') IS NOT NULL
               AND to_regclass('mom_mes.mes_changeover_execution') IS NOT NULL
               AND to_regclass('mom_mes.mes_task_device_record') IS NOT NULL
            """)
    boolean attributionEvidenceInstalled();
}

