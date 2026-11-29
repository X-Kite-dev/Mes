package com.kitex.mom.mes.dto;

import com.kitex.mom.mdm.dto.MdmRouteEngineeringDTO;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** 独立手工建单的候选、受理回执与原工单摘要。 */
public final class MesManualTaskView {
    private MesManualTaskView() {
    }

    /** 新建页按当前租户、工厂和产品读取可用的工程版本及数量规则。 */
    public record Candidates(
            String contractVersion,
            String tenantId,
            String factoryCode,
            String actorId,
            String productCode,
            @Schema(description = "产品当前的生产计量口径，WHOLE_IN_ORDER 为整件，PROPORTIONAL 为可分割")
            String inboundAllocationMode,
            List<MdmRouteEngineeringDTO.ProductionCandidate> candidates) {
    }

    /** 请求人的原命令及其受理状态，已生成工单时包含原单摘要。 */
    public record Receipt(
            String contractVersion,
            String tenantId,
            String factoryCode,
            String actorId,
            String requestId,
            String state,
            boolean exists,
            MesManualTaskCommand command,
            String fingerprint,
            Task task) {
    }

    /** 原工单的当前状态与冻结信息，用于同号恢复后的回显。 */
    public record Task(
            String id,
            String code,
            String status,
            String delFlag,
            Integer engineeringVersionNo,
            @Schema(description = "建单时冻结的物料计量口径，旧数据未记录时为空")
            String inboundAllocationMode,
            String acceptedAt) {
    }
}
