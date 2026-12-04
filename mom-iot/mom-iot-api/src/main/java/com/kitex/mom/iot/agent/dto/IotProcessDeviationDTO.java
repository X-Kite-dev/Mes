package com.kitex.mom.iot.agent.dto;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.experimental.Accessors;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/** 工艺参数异常的逐点证据合同；数值由 IoT 确定性计算而非模型生成。 */
public final class IotProcessDeviationDTO {

    private IotProcessDeviationDTO() {
    }

    @Data
    @Accessors(chain = true)
    @Schema(description = "工艺参数异常受控取证请求")
    public static class Query {
        @NotBlank
        @Size(max = 100)
        private String factoryCode;
        @NotBlank
        private String sourceType;
        @Size(max = 100)
        private String taskCode;
        private Long alarmEpisodeId;
        @Size(max = 100)
        private String deviceCode;
        @Size(max = 100)
        private String routeNodeCode;
        @Size(max = 100)
        private String parameterIdentifier;
        /** 仅在原业务处置完成后的效果观察使用；仍须由 MES 实际 RUN 生产段限定。 */
        @JsonDeserialize(using = ObservationStartReader.class)
        private LocalDateTime observationStartTime;
    }

    /** 保留调用方的观察起点精度，兼容独立 AI 服务的 ISO 时间和原业务的本地日期时间。 */
    public static class ObservationStartReader extends JsonDeserializer<LocalDateTime> {
        @Override
        public LocalDateTime deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            String value = parser.getValueAsString();
            if (value != null) {
                try {
                    return LocalDateTime.parse(value.replace(' ', 'T'));
                } catch (DateTimeParseException invalid) {
                    throw context.weirdStringException(value, LocalDateTime.class, "复测开始时间格式无效");
                }
            }
            return (LocalDateTime) context.handleUnexpectedToken(LocalDateTime.class, parser);
        }
    }

    @Data
    @Accessors(chain = true)
    @Schema(description = "生产节点逐点偏差及业务来源的冻结证据")
    public static class Evidence {
        private String toolCode;
        private String factoryCode;
        private String sourceType;
        @JsonSerialize(using = ToStringSerializer.class)
        private Long alarmEpisodeId;
        private String alarmStatus;
        private String taskCode;
        /** MES 原工单产品编码；仅作跨工单可比性验证，不由IoT采样推断。 */
        private String productCode;
        private String routeNodeCode;
        private String processCode;
        private String deviceCode;
        private String parameterIdentifier;
        private String parameterName;
        private String unit;
        private BigDecimal lowerLimit;
        private BigDecimal upperLimit;
        private Integer continuousDeviationSeconds;
        private String processParameterStandardNo;
        private Integer processParameterStandardVersion;
        private String processParameterSnapshotFingerprint;
        private String mesScopeFingerprint;
        private LocalDateTime observedAt;
        /** 本次实际参与指标计算的生产时间范围，不能与整张工单的累计范围混淆。 */
        private LocalDateTime measurementStartTime;
        private LocalDateTime measurementEndTime;
        private Long measurementWindowSeconds;
        /** 有未结束的 MES RUN 段时证据仍会增长，不能作为最终效果快照。 */
        private Boolean measurementWindowsClosed;
        private Long totalSampleCount;
        private Long goodSampleCount;
        private Long nonGoodSampleCount;
        private Long invalidNumericCount;
        private Long outOfLimitSampleCount;
        private Long cumulativeOutOfLimitSeconds;
        private Long longestOutOfLimitSeconds;
        private Integer deviationEpisodeCount;
        private BigDecimal deviationArea;
        private BigDecimal trendSlopePerHour;
        private Long maximumSampleGapSeconds;
        private String evidenceStatus;
        private List<Sample> trend = new ArrayList<>();
        private List<DeviationEpisode> episodes = new ArrayList<>();
        private List<String> dataGaps = new ArrayList<>();
        private List<String> evidenceRefs = new ArrayList<>();
        private String factFingerprint;
        private Boolean truncated;
    }

    @Data
    @Accessors(chain = true)
    public static class Sample {
        /** IoT 原始采样记录主键，传到浏览器时保留完整精度。 */
        @JsonSerialize(using = ToStringSerializer.class)
        private Long propertyId;
        private LocalDateTime collectTime;
        private BigDecimal numericValue;
        private String qualityCode;
        private Boolean outOfLimit;
        /** 新实际 RUN 生产段的首个采样点；绘图及区段统计不得跨此点连线。 */
        private Boolean segmentStart;
    }

    @Data
    @Accessors(chain = true)
    public static class DeviationEpisode {
        private LocalDateTime startTime;
        private LocalDateTime endTime;
        private Long durationSeconds;
        private BigDecimal area;
        @JsonSerialize(using = ToStringSerializer.class)
        private Long firstPropertyId;
        @JsonSerialize(using = ToStringSerializer.class)
        private Long lastPropertyId;
        private Integer sampleCount;
        /** 区段内距离冻结限值最远的实测值，保留原参数精度。 */
        @JsonSerialize(using = ToStringSerializer.class)
        private BigDecimal peakValue;
        /** 最大越界量，单位与冻结参数一致。 */
        @JsonSerialize(using = ToStringSerializer.class)
        private BigDecimal peakExcess;
        /** 最大越界点触及的限值方向，LOW 为低于下限，HIGH 为高于上限。 */
        private String peakSide;
        /** 首次出现该最大越界量的原始采集时间。 */
        private LocalDateTime peakTime;
    }
}
