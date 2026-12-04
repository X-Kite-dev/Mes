package com.kitex.mom.qms.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

public final class QmsInspectionPieceEntryDTO {
    private QmsInspectionPieceEntryDTO() {}

    public static final String SCHEMA = "QMS_INSPECTION_PIECE_ENTRY@1";

    public record Entry(
            String sessionId,
            String taskCode,
            String produceTaskCode,
            String sourceRouteNodeCode,
            String workerCode,
            String worksiteCode,
            String requestId,
            String capturedAt,
            String fingerprint) {}

    /** 本件复检实际绑定的MES报工轮次，零为第一次返工完工。 */
    public record ReworkEvidence(
            String completionReceiptId,
            String reportId,
            String mesTaskId,
            String arrangeId,
            int completionVersion) {}

    public record View(
            String schemaVersion,
            String tenantId,
            String factoryCode,
            String taskId,
            String pieceId,
            String identifier,
            String basisFingerprint,
            String availability,
            Entry entry,
            boolean firstPassEligible,
            String evidenceTiming,
            String evidenceCapturedAt,
            @JsonInclude(JsonInclude.Include.NON_NULL) ReworkEvidence reworkEvidence) {
        public View(String schemaVersion, String tenantId, String factoryCode, String taskId, String pieceId,
                String identifier, String basisFingerprint, String availability, Entry entry,
                boolean firstPassEligible, String evidenceTiming, String evidenceCapturedAt) {
            this(schemaVersion, tenantId, factoryCode, taskId, pieceId, identifier, basisFingerprint,
                    availability, entry, firstPassEligible, evidenceTiming, evidenceCapturedAt, null);
        }
    }
}
