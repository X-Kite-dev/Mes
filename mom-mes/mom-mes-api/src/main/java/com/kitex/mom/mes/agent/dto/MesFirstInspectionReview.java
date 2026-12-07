package com.kitex.mom.mes.agent.dto;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 开工准备工作台按原派工回看的首件检验、变化点审批及执行事实。
 * @param tenantId 原租户
 * @param factoryCode 原工厂
 * @param arrangeId 原派工主键
 * @param arrangeCode 派工号
 * @param taskCode 工单号
 * @param operationCode 工序任务号
 * @param dispatchStatus 读取时的派工状态
 * @param observedAt 本次读取时间
 * @param rows 本页首检记录，按原记录主键倒序
 * @param more 是否还有更早的记录
 */
public record MesFirstInspectionReview(String tenantId, String factoryCode, String arrangeId, String arrangeCode,
        String taskCode, String operationCode, String dispatchStatus, LocalDateTime observedAt, List<Row> rows, boolean more) {

    /**
     * @param recordId MES 首检记录主键
     * @param taskId 对应 QMS 任务主键，任务未生成时为空
     * @param requestId 原始报检请求号，旧数据可空
     * @param name 原检验规则名称
     * @param gateStatus 质量门记录的检验判定
     * @param result QMS 的判定或处置结果，用于区分检验合格、免检与处置放行
     * @param evidenceState ACTIVE 为已应用事件，LEGACY 为最近一次同步，其他状态须核原事件
     * @param checkedAt 实际检验回执的应用或同步时间
     * @param totalQty 原质检任务的受检批数量，未取得有效回执时为空
     * @param handledQty 原质检任务累计已处置数量
     * @param usableQty 原质检任务累计可用数量
     * @param change 与该次首检精确绑定的变化点，普通工序首检为空
     */
    public record Row(String recordId, String taskId, String requestId, String name, String gateStatus, String result,
            String evidenceState, LocalDateTime checkedAt, Integer totalQty, Integer handledQty, Integer usableQty, Change change) {
    }

    /**
     * @param code 变化点事件号
     * @param status 原处置状态
     * @param requiresRelease 是否要求独立复产审批
     * @param assignedNames 当前待接收、处置、验证或复产审批环节配置的人员姓名，其他阶段或历史缺项为空
     * @param decision 本轮有效的批准或退回决定，历史审批不作为当前结论
     * @param decidedAt 本轮有效审批决定的时间，尚未决定时为空
     * @param actualRunAt 本轮有效批准后原派工首次确认的生产时间，未核实时为空
     * @param releaseState 当前审批阶段，包含处置中、待审、已批、退回、重新处置、取消、不适用和待核
     * @param approverName 原审批决定的人员，尚无决定或历史缺项时为空
     * @param releaseDeadline 当前待审批的截止时点，其他阶段为空
     * @param runState 同一派工的复产核对结果，待开工、缺暂停、时序冲突、派工已结束或无法归属时分别返回
     * @param pauseConfirmedAt 本轮已核对的暂停时点，缺少同源事实时为空
     * @param runSegmentId 本轮实际开工时段主键，精确文本，未核实时为空
     */
    public record Change(String code, String status, Boolean requiresRelease, String assignedNames, String decision,
            LocalDateTime decidedAt, LocalDateTime actualRunAt, ReleaseState releaseState, String approverName,
            LocalDateTime releaseDeadline, RunState runState, LocalDateTime pauseConfirmedAt, String runSegmentId) {
    }

    /** 原变化点的当前审批阶段。 */
    public enum ReleaseState {
        NOT_REQUIRED, IN_PROGRESS, PENDING, APPROVED, REJECTED, REOPENED, CANCELLED, UNVERIFIED
    }

    /** 当前批准与派工真实生产时段的核对结果。 */
    public enum RunState {
        STARTED, AWAITING_START, NO_RESTART_REQUIRED, MISSING_PAUSE, TIMELINE_CONFLICT, OUT_OF_SCOPE, DISPATCH_ENDED, UNVERIFIED
    }
}
