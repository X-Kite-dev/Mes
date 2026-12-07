package com.kitex.mom.plan.vo;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 所选 APS 工序的工装余寿与开工前换装机会。数量沿用工装计量单位，十进制文本保留原精度。
 * @param toolingCode 冻结的实物编码
 * @param routeId 本工序工艺路线主键，可回到原路线核对工装配置
 * @param routeNodeCode 本工序的稳定路线节点编码
 * @param scheduledStart 本工序排定开工时间
 * @param life 排产时按工序冻结的寿命测算
 * @param currentRemaining MDM 本次查询的台账余寿，可空
 * @param currentUnit 本次查询台账的寿命单位
 * @param qualification 原工装当前不能继续生产的原因，可空
 * @param reason 窗口无法提供时的业务原因
 * @param previousUse 查询范围内最晚结束的其他工装占用，可空
 * @param registered 本次范围内最近开工时点的三条 MDM 有效停用原单，可供办理后复核
 * @param windows 最接近开工的三个候选时段，尚未占位
 */
public record PlnToolingWindowReview(String toolingCode, String routeId, String routeNodeCode,
        LocalDateTime scheduledStart, Life life, String currentRemaining, String currentUnit,
        String qualification, String reason, PreviousUse previousUse, List<Stop> registered, List<Window> windows) {

    /**
     * 方案内所有已分配的「工序、实物」组合。数量分别统计预警／耗尽／不足和待核，
     * 焦点优先列出风险，再列日期最早的工序，最多六项。
     * @param allocations 分配组合总数
     * @param attention 预计到达预警、耗尽或余寿不足的组合数
     * @param unknown 缺寿命依据的组合数
     * @param focus 可直接打开原工序的重点实物
     */
    public record Summary(int allocations, int attention, int unknown, List<Focus> focus) { }

    /**
     * @param operationId 原工序主键，文本传递以保留雪花号精度
     * @param issueNo 生产计划号
     * @param processName 工序名称
     * @param toolingCode 已排定的工装编码
     * @param scheduledStart 排定开工时间
     * @param state 预计余寿分级，与 Life.state 同义
     * @param remainingAfter 该工序结束后预计余寿，可空
     * @param unit 原工装寿命单位
     */
    public record Focus(String operationId, String issueNo, String processName, String toolingCode,
            LocalDateTime scheduledStart, String state, String remainingAfter, String unit) { }

    /**
     * @param unit 工装计量单位
     * @param mode 工艺节点核算模式
     * @param remaining 排产时台账余寿
     * @param reservedBefore 求解器当时已计入的预占量，历史版本可能未记录
     * @param required 本工序预占量
     * @param remainingAfter 先扣其他预占再扣本工序后的预计余寿
     * @param warningAt 工装档案中的预警阈值
     * @param state UNKNOWN 待核、UNLIMITED 未设设计寿命、AVAILABLE 足够、WARNING 到达预警、EXHAUSTED 用尽、SHORT 不足
     */
    public record Life(String unit, String mode, String remaining, String reservedBefore, String required,
            String remainingAfter, String warningAt, String state) { }

    /**
     * @param issueNo 使用该实物的生产计划编号
     * @param processName 使用该实物的工序名称
     * @param end 该工序排定释放实物的时间
     */
    public record PreviousUse(String issueNo, String processName, LocalDateTime end) { }

    /**
     * @param recordId MDM 已登记停用窗口的原记录号
     * @param type 原登记的停用类型
     * @param start 登记开始时间
     * @param end 登记结束时间
     */
    public record Stop(String recordId, String type, LocalDateTime start, LocalDateTime end) { }

    /**
     * @param start 可安排的开始时间（含）
     * @param end 可安排的结束时间（不含）
     */
    public record Window(LocalDateTime start, LocalDateTime end) { }
}
