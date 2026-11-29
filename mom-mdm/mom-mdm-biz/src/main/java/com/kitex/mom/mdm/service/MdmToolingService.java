package com.kitex.mom.mdm.service;

import com.kitex.mom.mdm.dto.*;
import com.kitex.mom.mdm.entity.MdmProcedureToolingRequirementEntity;
import com.kitex.mom.mdm.entity.MdmToolingEntity;

import java.util.List;

public interface MdmToolingService {
    List<MdmToolingEntity> listToolings(String toolingType, Boolean enabledOnly);

    Long saveTooling(MdmToolingEntity tooling);

    Boolean removeTooling(Long id);

    MdmToolingProfileDTO getProfile(String toolingCode);

    Boolean saveProfile(String toolingCode, MdmToolingProfileDTO profile);

    List<MdmProcedureToolingRequirementEntity> getRequirements(String routeCode, String processCode);

    Boolean saveRequirements(String routeCode, String processCode,
                             List<MdmProcedureToolingRequirementEntity> requirements);

    List<MdmProcedureToolingRequirementEntity> getNodeRequirements(String routeCode, String routeNodeCode);

    Boolean saveNodeRequirements(String routeCode, String routeNodeCode,
                                 List<MdmProcedureToolingRequirementEntity> requirements);

    List<MdmToolingCandidateDTO> availability(MdmToolingAvailabilityQueryDTO query);

    /**
     * 在当前租户、工厂内原子登记整套工装用量。
     * @param request 原始业务类型、单号、请求号及各件工装用量（工装台账寿命单位）
     * @return 按编码排序的逐件扣减回执，同号同内容重取原流水；改动原单或用量拒绝
     */
    List<MdmToolingUsageResultDTO> consumeLife(MdmToolingUsageRequestDTO request);
}
