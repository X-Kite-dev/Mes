package com.kitex.mom.mes.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.kitex.mom.mes.dto.MesTaskReportFeedVO;
import com.kitex.mom.mes.dto.MesTaskReportUnqualifiedVO;
import com.kitex.mom.mes.dto.MesTaskReportVO;
import com.kitex.mom.mes.entity.MesAutoReportRuleEntity;
import com.kitex.mom.mes.entity.MesTaskReportEntity;

/**
 * 生产报工
 *
 * @author kitex
 * @since 2025-05-06
 */
public interface MesTaskReportService extends IService<MesTaskReportEntity> {

    /**
     * 生产报工
     *
     * @param params
     */
    void report(MesTaskReportVO params);

    /**
     * 移动端扫码过站报工；服务端按移动端入口校验执行模板。
     */
    void reportMobile(MesTaskReportVO params);

    /**
     * 受控系统集成报工；调用方必须具备独立接口权限。
     */
    void reportIntegration(MesTaskReportVO params);

    /**
     * 按设备原事件记产。新报工须携带设备编码和采集时间，时间不得早于派工实际开工。
     */
    void reportAuto(MesTaskReportVO params);

    /**
     * 在派工行锁内重验采集时间、设备和实际工位，避免事件选单到记产之间发生归属变更。
     *
     * @param params 按原事件冻结的报工命令
     * @param rule 事件处理器在同一事务中锁定的设备规则
     */
    void reportAuto(MesTaskReportVO params, MesAutoReportRuleEntity rule);

    /**
     * 生产报工-不合格品填报
     *
     * @param params
     */
    void unqualified(MesTaskReportUnqualifiedVO params);

    /**
     * 生产报工-投料
     *
     * @param params
     */
    void feed(MesTaskReportFeedVO params);

}
