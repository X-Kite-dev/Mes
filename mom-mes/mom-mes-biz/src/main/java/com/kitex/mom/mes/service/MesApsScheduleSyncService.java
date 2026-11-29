package com.kitex.mom.mes.service;

import com.kitex.mom.mes.dto.MesApsLocalScheduleDTO;
import com.kitex.mom.mes.dto.MesShortageBatchDTO;
import com.kitex.mom.mes.dto.MesApsPublicationProbeDTO;

import java.util.List;

public interface MesApsScheduleSyncService {
    MesApsLocalScheduleDTO.StateBundle operationStates(String planNo, String factoryCode);

    /** 取缺料候选的原工序与派工。涉及多物理工单或共享来源时须按执行批次办理。 */
    MesApsLocalScheduleDTO.StateBundle shortageStates(String planNo, String factoryCode);

    /** 按批次接单身份及全部来源查工序，未接单明确返回空工单状态，来源冲突则拒绝。 */
    MesApsLocalScheduleDTO.StateBundle shortageBatchStates(String planNo, String factoryCode, MesShortageBatchDTO batch);

    MesApsLocalScheduleDTO.ApplyReceipt apply(MesApsLocalScheduleDTO.ApplyCommand command);

    /** 核对缺料决策的实名原命令、当前派工和补偿记录。只核回执时，缺少原应用即拒绝。 */
    MesApsLocalScheduleDTO.ApplyReceipt applyShortageDecision(MesApsLocalScheduleDTO.ApplyCommand command,
                                                             boolean receiptOnly);

    /**
     * 只读一致性采集当前计划是否仍匹配原命令，不要求工序仍未执行，也不改现场事实。
     */
    MesApsPublicationProbeDTO.CurrentSchedule verifyAppliedSchedule(MesApsLocalScheduleDTO.ApplyCommand command,
                                                                    List<String> expectedProcessCodes);

    /**
     * 新合同同时核完整节点与主工序对应，不以主工序去重掩盖重复节点。
     */
    MesApsPublicationProbeDTO.CurrentSchedule verifyAppliedSchedule(MesApsLocalScheduleDTO.ApplyCommand command,
                                                                    List<String> expectedProcessCodes, List<String> expectedSourceRouteNodeCodes);
}
