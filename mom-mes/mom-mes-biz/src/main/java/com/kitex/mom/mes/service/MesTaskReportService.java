package com.kitex.mom.mes.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.kitex.mom.mes.dto.MesBatchReworkReportDTO;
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
     * 查询同厂派工当前可报份额，或按原动作回读已提交的实际报工。
     * @param id 实际派工主键
     * @param actionId 要恢复的原报工动作，空值表示查询当前余额
     * @return 当前份额、原回执或不存在时的空值
     */
    MesBatchReworkReportDTO.View readBatchReport(Long id, String actionId);

    /**
     * 沿实际开工和本次所选原库存份额办理原生数量报工。
     * @param id 实际派工主键
     * @param raw 原动作、首次实际开工动作及已选原实物份额
     * @param mobile 是否由控制器确认使用移动报工渠道
     * @return 正式报工、待复检入库及原判退实物扣减回执
     */
    MesBatchReworkReportDTO.View reportBatch(Long id, String raw, boolean mobile);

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
	 * 组合生产报工持同一 MES 事务生成原不良单及 PLAN 待发通知。
	 * @param params 与本次实际生产段关联的原不良报工命令
	 */
	void unqualifiedInProductionTransaction(MesTaskReportUnqualifiedVO params);

	/**
	 * 仅已完成现场准入的原生隔离采集可走同件接续库存。
	 *
	 * @param params 原生不良命令
	 * @param expectedLocalReceiptId 采集原文冻结的实际签收事件，须与当前规范码及派工一致
	 */
	void unqualifiedInProductionTransaction(MesTaskReportUnqualifiedVO params, long expectedLocalReceiptId);

	/**
	 * 组合生产报工持同一 MES 事务生成原良品单，关联的 PLAN 判退随原待发通知提交。
	 * @param params 来自已锁定实际派工和生产段的原良品报工命令
	 * @param channel 原授权工站或移动入口
	 */
	void reportInProductionTransaction(MesTaskReportVO params, com.kitex.mom.mes.enums.MesReportChannelEnum channel);

    /**
     * 生产报工-投料
     *
     * @param params
     */
    void feed(MesTaskReportFeedVO params);

}
