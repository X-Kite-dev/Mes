package com.kitex.mom.mes.dto;

/** Read-only exact lookup; operator-observed SN is not physical identity certification. */
public final class MesInspectionPieceEntryDTO {
    private MesInspectionPieceEntryDTO() {}

    public static final String SCHEMA = "MES_INSPECTION_PIECE_ENTRY@1";

    public record Query(
            String requestId, String commandFingerprint, String operationCode, String identifier) {}

    public record View(
            String schemaVersion,
            String availability,
            String tenantId,
            String factoryCode,
            String identifier,
            MesInspectionProductionBasisDTO.Evidence productionBasis,
            MesWorkpieceTimeDTO.EntrySource entry) {}

    public static final String REWORK_SCHEMA = "MES_REWORK_WORKPIECE_OBSERVATION@1";

    /** 实际QMS子复检与原规范码；提供会话时只能核对该次START。 */
    public record ReworkQuery(String inspectionId, String sourceRequestId, String identifier, String sessionId) {}

    /** 原完工收件绑定的报工、返工工单和派工，零表示初次完工。 */
    public record ReworkAttempt(
            String completionReceiptId,
            String reportId,
            String taskId,
            String arrangeId,
            String taskCode,
            String produceTaskCode,
            int completionVersion) {}

    /** 现场观察和原完工关系；资料未取得时不替代原复检事实。 */
    public record ReworkObservation(
            String schemaVersion,
            String availability,
            String tenantId,
            String factoryCode,
            String inspectionId,
            String sourceRequestId,
            String identifier,
            ReworkAttempt attempt,
            MesWorkpieceTimeDTO.EntrySource entry) {}
}
