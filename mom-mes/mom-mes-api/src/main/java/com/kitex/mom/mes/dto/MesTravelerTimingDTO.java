package com.kitex.mom.mes.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * 操作员在线核时的快照。时间均为本次数据库取时口径，报工事务会重新计算。
 *
 * @param arrangeCode 本人选择的派工单号
 * @param submittedIdentifier 本次实际扫入的卡码或外码
 * @param canonicalIdentifier 本工单解析到的规范流转卡码
 * @param checkedAt 数据库核对时刻，保留原始精度
 * @param dispatchPaused 本次核时锁定的目标派工是否处于暂停状态
 * @param lateReview 已超原工艺窗口时的原规则延期边界；没有超时时为空
 * @param windows 目标工序冻结的各条时间规则，空列表表示未配置时间窗口
 */
@Schema(description = "本人流转卡派工的报工时间窗口")
public record MesTravelerTimingDTO(String arrangeCode, String submittedIdentifier, String canonicalIdentifier,
        String checkedAt, List<Window> windows, boolean dispatchPaused, LateReview lateReview) {

    /**
     * @param arrangeCode 本人所选派工编码
     * @param taskCode 原生产工单
     * @param operationCode 实际目标工序任务号
     * @param routeNodeCode 下达时冻结的目标节点，旧工单可能未登记
     * @param rules 工单出生时适用于目标工序的规则；不包含任何尚未发生的报工时刻
     */
    @Schema(description = "流转卡派工冻结的工艺时限")
    public record Configuration(String arrangeCode, String taskCode, String operationCode, String routeNodeCode,
            List<FrozenRule> rules) {
    }

    /**
     * @param name 工艺规则名称
     * @param sourceOrder 来源工单，正式返工可与目标工单不同
     * @param sourceTask 来源实际工序任务号
     * @param sourceNode 来源工序的稳定路线节点，旧工单可空
     * @param sourceName 来源任务留存的工序名称，旧数据可空
     * @param sourceEvent 从工序开工、完工或同标识合格报工计时
     * @param minSeconds 最少等待秒数；空表示未限制
     * @param maxSeconds 最长允许秒数；空表示未限制
     * @param lateExceptionSeconds 可另行申请延期的额外秒数上限；空表示禁止延期
     * @param clockMode 自然时间或扣除目标派工实际业务暂停
     * @param sourceVisit 同标识来源轮次选择；普通规则空值按原首轮约束执行
     * @param rework 是否按返工批准单跨工单计时
     */
    @Schema(description = "已冻结的来源工序和时间边界")
    public record FrozenRule(String name, String sourceOrder, String sourceTask, String sourceNode, String sourceName,
            String sourceEvent, String minSeconds, String maxSeconds, String lateExceptionSeconds,
            String clockMode, String sourceVisit, boolean rework) {
    }

    /**
     * 一条已根据实际来源和派工暂停计算的窗口，多个窗口须同时满足。
     *
     * @param ruleName 冻结的规则名称
     * @param sourceTaskCode 计时来源的实际工序任务编码
     * @param sourceReportId 同卡来源合格报工主键，按工单开完工计时则为空
     * @param sourceEvent ACCEPTED_REPORT、START 或 FINISH
     * @param sourceTime 来源事件的业务时刻
     * @param earliest 允许报工的最早时刻，未限制时为空
     * @param deadline 原规则最晚时刻，未限制时为空
     * @param extensionAllowed 冻结的本条工艺规则是否允许办理超时延期
     * @param pause 按目标派工有效工时计时的实际扣除；自然时间规则为空
     * @param state WAITING 尚需等待、IN_WINDOW 在原窗口内、LATE 已超原窗口
     * @param seconds 等待时向上取整的秒数，窗口内距截止的完整秒数，其他情况为空
     */
    @Schema(description = "单条报工时间规则的现场核对结果")
    public record Window(String ruleName, String sourceTaskCode, String sourceReportId, String sourceEvent,
            String sourceTime, String earliest, String deadline, String state, String seconds,
            @JsonInclude(JsonInclude.Include.ALWAYS) PauseAdjustment pause, boolean extensionAllowed) {
    }

    /**
     * @param seconds 来源时刻至数据库核对时刻之间，本派工已证明的暂停秒数，保留微秒
     * @param baseEarliest 未扣暂停时的最早时刻，未设最短等待时为空
     * @param baseDeadline 未扣暂停时的截止时刻，未设最长期限时为空
     */
    @Schema(description = "本次工序计时实际采用的暂停扣除")
    public record PauseAdjustment(String seconds, String baseEarliest, String baseDeadline) {
    }

    /**
     * @param state WITHIN_LIMIT 仍在原工艺可申请边界内，WAIT_OTHER 有其他规则尚需等待，NO_NEW_REQUEST 已无可申请的整秒，EXPIRED 已过硬上限，NOT_ALLOWED 含禁止延期的超时规则
     * @param limitUntil 全部适用上限中最早的绝对时刻，包含原规则允许的延期；本次核对不会授予许可
     */
    @Schema(description = "原工艺对超时报工的处理边界")
    public record LateReview(String state, String limitUntil) {
    }
}
