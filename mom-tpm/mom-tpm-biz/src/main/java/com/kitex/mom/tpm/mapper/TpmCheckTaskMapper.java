package com.kitex.mom.tpm.mapper;

import com.kitex.common.data.datascope.MomBaseMapper;
import com.kitex.mom.tpm.entity.TpmCheckTaskEntity;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface TpmCheckTaskMapper extends MomBaseMapper<TpmCheckTaskEntity> {

    /** 按 MDM 留存的原任务主键、实际组织和设备核查 TPM 办结记录及对应开机事件。 */
    @Select("""
            SELECT EXISTS (
                SELECT 1 FROM mom_tpm.tpm_check_task t
                WHERE t.id = #{id} AND t.tenant_id = #{tenant} AND t.factory_code = #{factory}
                  AND t.device_code = #{device} AND t.del_flag = '0' AND t.source = 'power'
                  AND t.state = '3' AND t.block_status = 'NONE'
                  AND EXISTS (SELECT 1 FROM mom_tpm.tpm_event_record e WHERE e.factory_code = t.factory_code
                              AND e.device_code = t.device_code AND e.event_source = 'power_on'
                              AND e.event_code = concat('TPI-', t.id))
            )
            """)
    boolean hasCompletedPower(@Param("id") long id, @Param("tenant") Long tenant,
                              @Param("factory") String factory, @Param("device") String device);
}
