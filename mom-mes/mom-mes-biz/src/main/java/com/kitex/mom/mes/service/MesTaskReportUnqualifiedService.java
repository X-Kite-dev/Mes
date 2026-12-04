package com.kitex.mom.mes.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.service.IService;
import com.kitex.mom.mes.dto.MesProductionNgSourceDTO;
import com.kitex.mom.mes.dto.MesUnqualifiedTimingRecordDTO;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskReportUnqualifiedEntity;
import com.kitex.mom.mes.enums.ReportModeEnum;

/**
 * 生产报工-不合格品上报
 *
 * @author kitex
 * @since 2025-05-06
 */
public interface MesTaskReportUnqualifiedService extends IService<MesTaskReportUnqualifiedEntity> {

    /**
     * 在真实不良上报原事务冻结计量、保存并精确回读；失败整笔回滚。
     * report同时携带服务器解析的规范码和原始输入；前序、时间和计量统一使用规范码。
     * originalInputJson保留原请求，不能为匹配前序或今日映射改写原号正文。
     */
    void saveFrozenSource(MesTaskReportUnqualifiedEntity report, MesTaskArrangeEntity arrange, ReportModeEnum mode,
                          String originalInputJson);

    /**
     * 在真实不良上报事务保存精确原报告并扣减委外签收原件。
     * outsourceSourcesJson 为原份额选择全文，普通报工为空；任一份额或计量不符时整笔回滚。
     */
    void saveFrozenSource(MesTaskReportUnqualifiedEntity report, MesTaskArrangeEntity arrange, ReportModeEnum mode,
                          String originalInputJson, String outsourceSourcesJson);

    /**
     * 原生隔离采集核对并耗用另一站实际签收的同件来源。普通或直接委外报工不填该签收号。
     *
     * @param report 待保存的真实不良报告
     * @param arrange 本次实际派工
     * @param mode 原冻结报工对象
     * @param originalInputJson 原生不良命令正文
     * @param outsourceSourcesJson 直接委外前序的来源份额原文；本地同件接续时必须为空
     * @param expectedLocalReceiptId 已确认的接续签收原号；既有报工路径为空
     */
    void saveFrozenSource(MesTaskReportUnqualifiedEntity report, MesTaskArrangeEntity arrange, ReportModeEnum mode,
                          String originalInputJson, String outsourceSourcesJson, Long expectedLocalReceiptId);

    /**
     * 回放核原证据，不再次读取当前MDM单位或创建库存。
     */
    void verifySource(MesTaskReportUnqualifiedEntity report);

    /**
     * 按实际租户/工厂查询原不良请求结果；不触发重新上报。
     */
    MesProductionNgSourceDTO source(String requestId);

    /**
     * 按实际租户/工厂分页查看原NG时间证据；不以GOOD报告或操作流水ID代替。
     */
    IPage<MesUnqualifiedTimingRecordDTO> timingPage(long current, long size, String taskCode,
                                                    String arrangeCode, String identifier);
}
