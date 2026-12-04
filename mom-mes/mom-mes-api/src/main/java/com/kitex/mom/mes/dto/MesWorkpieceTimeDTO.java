package com.kitex.mom.mes.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.kitex.mom.mes.entity.MesWorkpieceTimeIntervalEntity;
import com.kitex.mom.mes.entity.MesWorkpieceTimeSessionEntity;
import lombok.Data;
import lombok.experimental.Accessors;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 现场工件计时不申报产量；标识依据始终为操作者观察，不能冒充实物绑定已核验。
 */
public final class MesWorkpieceTimeDTO {

    private MesWorkpieceTimeDTO() {
    }

    @Data
    @Accessors(chain = true)
    public static class Command {
        private String requestId;
        private String arrangeId;
        private String action;
        private String identifierType;
        private String identifier;
        private Long expectedVersion;
        private String reasonCode;

        /**
         * 当前派工的完工轮次。再次完工后必须回传所见值，早期请求省略以保留原命令指纹。
         */
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private Integer completionVersion;

        @JsonAnySetter
        public void rejectUnknown(String field, Object value) {
            throw new IllegalArgumentException("工件计时不支持字段：" + field);
        }
    }

    public record Receipt(String contractVersion, String requestId, String action, String sessionId,
                          String arrangeId, String identifierType, String identifier, String status, String pauseSource,
                          long versionNo, LocalDateTime capturedAt, String captureBasis,
                          @JsonInclude(JsonInclude.Include.NON_NULL) Integer completionVersion) {
    }

    public record Resolution(String contractVersion, String requestId, String state, Receipt receipt) {
    }

    /** 来源是实际START留存；人工标识仍不是实物认证，不提供首次合格资格。 */
    public record EntrySource(String sessionId, String taskCode, String produceTaskCode,
                              String sourceRouteNodeCode, String workerCode, String worksiteCode,
                              String requestId, String capturedAt, String fingerprint) {}

    public record EntrySources(String availability, List<EntrySource> entries) {}

    /**
     * 当前派工真实状态及完工轮次。逐件返工原件规范码为空时沿常规扫码。
     * entryRunId 只在本轮已经恢复生产且存在真实开放区间时返回，历史会话和区间按自己的轮次查看。
     */
    public record View(String tenantId, String factoryCode, String arrangeId, String captureBasis, String notice,
                       List<MesWorkpieceTimeSessionEntity> sessions,
                       List<MesWorkpieceTimeIntervalEntity> intervals, int sessionPage, int sessionPageSize,
                       long sessionTotal, int intervalPage, int intervalPageSize, long intervalTotal,
                       EntrySources entrySources, int completionVersion, String arrangeStatus,
                       String canonical, String entryRunId) {
    }
}
