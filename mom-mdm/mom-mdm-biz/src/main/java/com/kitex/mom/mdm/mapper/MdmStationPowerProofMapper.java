package com.kitex.mom.mdm.mapper;

import com.kitex.mom.mdm.dto.MdmInspectionPowerCommand;
import com.kitex.mom.mdm.dto.MdmStationPowerProof;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 工站点检开机与 MDM 实物状态同事务留证，历史只读。 */
@Mapper
public interface MdmStationPowerProofMapper {

    /** 保存设备与模具的原检项归属，实物主键保留在主数据凭证中。 */
    @Insert("""
            INSERT INTO mom_mdm.mdm_station_power_proof
                (tenant_id, factory_code, actor_id, request_id, arrange_id, worksite_code,
                 device_id, device_code, mold_id, mold_code, device_task_id, mold_task_id)
            VALUES (#{tenant}, #{factory}, #{actor}, #{c.station.requestId}, #{c.station.arrangeId},
                    #{c.station.worksiteCode}, #{c.device.id}, #{c.device.code}, #{c.mount.id}, #{c.mount.code},
                    #{c.station.deviceTaskId}, #{c.station.moldTaskId})
            """)
    int record(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("actor") Long actor,
               @Param("c") MdmInspectionPowerCommand command);

    /** 只读对应组织和实名人员的原请求。 */
    @Select("""
            SELECT request_id, arrange_id::text, worksite_code, device_code, mold_code, device_task_id::text, mold_task_id::text, applied_at
            FROM mom_mdm.mdm_station_power_proof
            WHERE tenant_id = #{tenant} AND factory_code = #{factory} AND actor_id = #{actor} AND request_id = #{request}
            """)
    MdmStationPowerProof find(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("actor") Long actor,
                              @Param("request") String request);
}
