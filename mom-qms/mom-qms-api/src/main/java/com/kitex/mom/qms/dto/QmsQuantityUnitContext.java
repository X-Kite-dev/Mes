package com.kitex.mom.qms.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * 实际工厂原检验任务的批内实物序号工作状态及已保存占用。
 *
 * @param tenantId 实际租户主键文本
 * @param factoryCode 当前已授权的实际工厂
 * @param taskId 原工序质检任务主键文本
 * @param state AVAILABLE为可启用、ACTIVE为已使用序号、UNAVAILABLE为本任务不能启用
 * @param quantity 原报工本次整批实收件数，以原送检单位计；不可用时为空
 * @param entries 原任务各检项实际已采集的批内序号；正式判定后沿同一原单保留回读
 * @param reason 当前不可启用、状态变化或应停止继续录入的原因；无需提示时为空
 * @param originToken 按来源编次的实送范围指纹，提交样本时逐条回传；普通单笔来源省略
 * @param origins 各原报工冻结的实送范围，按本批全局件序排序；普通单笔来源省略
 */
public record QmsQuantityUnitContext(
        String tenantId,
        String factoryCode,
        String taskId,
        State state,
        Integer quantity,
        List<Entry> entries,
        String reason,
        @JsonInclude(JsonInclude.Include.NON_NULL) String originToken,
        @JsonInclude(JsonInclude.Include.NON_NULL) List<Origin> origins) {

    /** 单笔报工上下文继续沿用原字段。 */
    public QmsQuantityUnitContext(String tenantId, String factoryCode, String taskId, State state, Integer quantity,
                                  List<Entry> entries, String reason) {
        this(tenantId, factoryCode, taskId, state, quantity, entries, reason, null, null);
    }

    /** 批内实物序号在当前检验任务的生命周期状态。 */
    public enum State {
        /** 尚未采样且当前原件可核实。 */
        AVAILABLE,
        /** 已产生真实批内序号记录；含任务结束后回读。 */
        ACTIVE,
        /** 当前任务不能启用批内序号。 */
        UNAVAILABLE
    }

    /**
     * 一个检验项目已保存的一件实物记录。
     *
     * @param detailId 实际工厂原任务的检验项目实例主键文本
     * @param unitOrdinal 实物在本次原报工实收批内的整数序号
     */
    public record Entry(String detailId, int unitOrdinal) {}

    /**
     * @param reportId 此实送范围对应的 MES 原报工主键文本
     * @param arrangeCode 此原报工所属派工编码
     * @param startOrdinal 本原报工在整批全局件序中的第一个编号，包含该编号
     * @param quantity 此原报工的净实送整件数，范围止于起始编号加件数减一
     * @param reportMode 原载体报工模式，流转卡或包装数量；普通数量来源省略
     * @param identifier 该报工绑定的原流转卡码或原包装码，普通数量来源省略
     */
    public record Origin(String reportId, String arrangeCode, int startOrdinal, int quantity,
                         @JsonInclude(JsonInclude.Include.NON_NULL) String reportMode,
                         @JsonInclude(JsonInclude.Include.NON_NULL) String identifier) {

        /** 兼容此前已冻结、只使用原报工和派工区间的数量来源。 */
        public Origin(String reportId, String arrangeCode, int startOrdinal, int quantity) {
            this(reportId, arrangeCode, startOrdinal, quantity, null, null);
        }
    }
}
