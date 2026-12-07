package com.kitex.mom.mes.agent.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;

/** 工艺异常处置后用于复测的实际工单。查询从原调查冻结的生产范围发起。 */
public final class MesSuccessorOrders {
    /** 服务间时间保留纳秒位数，原业务与候选分界在同一秒内也能精确核对。 */
    public static final String WIRE_TIME = "yyyy-MM-dd'T'HH:mm:ss.SSSSSSSSS";

    private MesSuccessorOrders() {
    }

    /**
     * @param factoryCode 当前获授权工厂
     * @param originalTaskCode 原调查工单，候选必须是另一张工单
     * @param productCode 原工单产品编码
     * @param deviceCode 原实际设备
     * @param routeNodeCode 原路线稳定节点
     * @param processCode 原主工序编码
     * @param parameterIdentifier 被调查的参数标识
     * @param originalSnapshot 原工单冻结参数正文 SHA-256
     * @param observedFrom 原业务关闭与转交登记的较晚时点
     * @param keyword 工单号包含的字面文本，可空
     * @param exactTaskCode 正式评价时限定再次核验的工单原号
     * @param current 页码，从 1 开始，每页 5 张
     */
    public record Query(@NotBlank @Size(max = 100) String factoryCode,
                        @NotBlank @Size(max = 100) String originalTaskCode,
                        @NotBlank @Size(max = 100) String productCode,
                        @NotBlank @Size(max = 100) String deviceCode,
                        @NotBlank @Size(max = 100) String routeNodeCode,
                        @NotBlank @Size(max = 100) String processCode,
                        @NotBlank @Size(max = 100) String parameterIdentifier,
                        @NotBlank @Pattern(regexp = "[0-9a-f]{64}") String originalSnapshot,
                        @NotNull @JsonFormat(pattern = WIRE_TIME) LocalDateTime observedFrom, @Size(max = 100) String keyword,
                        @Size(max = 100) String exactTaskCode, @Min(1) @Max(100000) int current) {
    }

    /**
     * @param taskCode 候选工单原号
     * @param selectable MES 已核实标准及实际生产段
     * @param reason 无法使用的业务原因，可选时为空
     * @param startedAt 第一段实际开始时间
     * @param finishedAt 最后一段实际结束时间
     * @param segments 本次设备及节点的有效 RUN 段数
     * @param productionSeconds 各实际段的整秒数之和，排除暂停间隔，未能核实时为空
     * @param snapshotFingerprint 此工单完整冻结正文摘要，用于与 IoT 回执核对
     * @param scopeFingerprint 此工单本次实际生产段的 MES 证据摘要
     */
    public record Order(String taskCode, boolean selectable, String reason, LocalDateTime startedAt,
                        LocalDateTime finishedAt, int segments, Long productionSeconds, String snapshotFingerprint, String scopeFingerprint) {
    }

    /**
     * @param tenantId 当前已授权租户，以字符串传输
     * @param factoryCode 当前工厂编码
     * @param originalTaskCode 原调查的工单号
     * @param originalSnapshot 原工单冻结正文摘要
     * @param observedFrom 本次复测时段下界
     * @param current 页码，从 1 开始
     * @param hasMore 当前条件下是否还有下一页
     * @param orders 本页工单及其生产段核验结果
     */
    public record Page(String tenantId, String factoryCode, String originalTaskCode, String originalSnapshot,
                       @JsonFormat(pattern = WIRE_TIME) LocalDateTime observedFrom, int current, boolean hasMore, List<Order> orders) {
    }
}
