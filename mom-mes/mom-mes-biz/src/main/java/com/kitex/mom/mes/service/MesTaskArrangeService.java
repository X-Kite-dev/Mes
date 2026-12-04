package com.kitex.mom.mes.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.IService;
import com.kitex.mom.mes.dto.*;
import com.kitex.mom.mes.entity.MesChangeoverExecutionEntity;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskExecutionSegmentEntity;
import com.kitex.mom.mes.entity.MesToolingExecutionEntity;
import com.kitex.mom.mes.vo.MesDispatchAllocationVO.Worksite;
import com.kitex.mom.tpm.dto.DeviceCheckTaskStartDto;
import com.kitex.mom.tpm.dto.TpmDevicePauseReceipt;

import java.util.List;
import java.util.function.Consumer;

/**
 * 生产派工
 *
 * @author kitex
 * @since 2025-05-06
 */
public interface MesTaskArrangeService extends IService<MesTaskArrangeEntity> {

    /**
     * 当前实际工厂的工单派工工作台；状态与派工计数均由服务端查询。
     */
    IPage<MesDispatchWorkbenchDTO> workbenchPage(long current, long size, String taskCode,
                                                 String matCode, String workshopCode, String status);

    /**
     * 批量派工
     *
     * @param dto
     */
    void arrange(MesTaskArrangeDTO dto);

    /**
     * 一个工单的多班次派工同事务提交，任一班次失败则整体回滚。
     */
    void arrangeBatch(List<MesTaskArrangeDTO> batches);

    /**
     * 创建真实分配派工：先按输入顺序生成ID/编码和冻结配置，回调写完整永久账后保存真实行。
     * @param taskCode 当前实际组织的原工单编码
     * @param lines 有序分配行，每行产生一条真实派工，回传列表顺序一致
     * @param beforeSave 必须在同一事务写完整命令和配额；失败使实际派工一起回滚
     * @param batchReworkAuthorized 本事务已核实批返工原件及整批派工范围
     * @return 本次实际保存的派工，严格与输入顺序一致
     */
    List<MesTaskArrangeEntity> arrangeAllocated(String taskCode, List<MesDispatchAllocationDTO.Line> lines,
            Consumer<List<MesTaskArrangeEntity>> beforeSave, boolean batchReworkAuthorized);

    /**
     * 修正审批事务的窄补派入口；不能绕过精确来源、员工和候选资源约束。
     */
    void arrangeCorrection(MesTaskArrangeDTO dto, Long correctionId);

    /**
     * 现场任务按当前租户工厂、班次、人员和工位统一查询，和状态计数保持同一口径。
     */
    IPage<MesTaskArrangeEntity> padPage(Page<MesTaskArrangeEntity> page, MesTaskArrangeEntity query);

	/**
	 * 从当前实际租户工厂读取准确的派工详情和现场停留标记。
	 * @param id 实际派工主键
	 * @return 当前实际工厂的派工明细
	 */
	MesTaskArrangeEntity observeScopedDetail(Long id);

    /**
     * 根据工位获取正在加工的任务
     *
     * @param shiftCode
     * @return
     */
    MesArrangeTaskVO getCurrentTask(String shiftCode, String workshopCode, String worksiteCode);

    /** 按精确ID读取当前实名工站任务；不传ID仍保持原唯一候选语义。 */
    MesArrangeTaskVO getCurrentTask(String shiftCode, String workshopCode, String worksiteCode, Long arrangeId);

    /** 当前实名工站的在制候选真分页，不以返回首条替用户选择。 */
    IPage<MesRunningDispatchVO> runningCandidates(Page<MesTaskArrangeEntity> page,
            String shiftCode, String workshopCode, String worksiteCode, String keyword);

    /** 按当前作业者、车间、班次及实际接收工位查看设备，多份活动派工时返回可选原单。 */
    MesArrangeDeviceVO getCurrentDevice(String shiftCode, String workshopCode, String worksiteCode);

    /** 按班次、车间和实际接收工位查询设备，多份活动派工时返回候选。 */
    default MesArrangeDeviceVO getRunningDevice(String shiftCode, String workshopCode, String worksiteCode) {
        return getRunningDevice(shiftCode, workshopCode, worksiteCode, null);
    }

    /** 明确选择派工时，重新核对该派工仍属于当前工站，已离站或完工须重新选择。 */
    MesArrangeDeviceVO getRunningDevice(String shiftCode, String workshopCode, String worksiteCode, Long arrangeId);

    /**
     * 获取bom信息
     *
     * @param code
     * @return
     */
    List<MdmBomChildListDTO> getBomList(String code);

    List<MdmBomChildListDTO> getBomListByTaskCode(String code);

    /**
     * pad查询状态列表
     *
     * @return
     */
    List<MesTaskArrangeStatusDTO> queryStatusList(String worksiteCode, String shiftCode, String workshopCode);

    /**
     * 暂停
     *
     * @param id
     */
    void pause(Long id);

    /**
     * 移动人工暂停使用永久原号贯穿TPM；不与安灯等安全控制入口混用。
     */
    TpmDevicePauseReceipt pauseFromTerminal(Long id, String requestId);

    /**
     * 安灯事件联动暂停，不依赖当前登录人是派工任务执行人。
     */
    void pauseByAndon(String arrangeCode);

    TpmDevicePauseReceipt pauseByAndon(String arrangeCode, String requestId);

    /**
     * 变化点事件联动暂停。请求号贯穿MES状态转换与TPM/MDM回执，供失败重试和审计使用。
     */
    TpmDevicePauseReceipt pauseByChangePoint(String arrangeCode, String requestId);

    /**
     * 接收
     *
     * @param id
     */
    void receive(Long id, String worksiteCode);

	/**
	 * 核对实际派工的原实物及当前接收状态，或读取指定原动作的已提交回执。
	 * @param id 实际派工主键
	 * @param actionId 原动作 UUID，空值读取当前状态
	 * @return 当前批返工原件或历史回执，普通派工和不存在的指定动作返回空
	 */
	MesBatchReworkStationDTO.View readBatchStationReceipt(Long id, String actionId);

	/**
	 * 由原派工员工在指定实际工位确认全部判退实物并办理普通派工接收。
	 * @param id 实际派工主键
	 * @param raw 含原 UUID、指定工位和逐笔实际证据的命令 JSON
	 * @return 同事务提交的到站实际回执，同原号返回首次回执
	 */
	MesBatchReworkStationDTO.View receiveBatchStation(Long id, String raw);

	/**
	 * 读取同实际派工当前首次开工状态或指定原动作的已提交回执。
	 * @param id 当前实际工厂的派工主键
	 * @param actionId 开工原动作 UUID，空值查询当前状态
	 * @return 批返工开工原件，普通派工及未受理的指定动作返回空
	 */
	MesBatchReworkStartDTO.View readBatchStart(Long id, String actionId);

	/**
	 * 由原派工员工确认实际签收并沿标准资源和物料门禁开始实际生产。
	 * @param id 当前实际工厂的派工主键
	 * @param raw 本次开工 UUID、原工位签收 UUID、实际工位的命令 JSON
	 * @param mobile 是否从移动执行入口发起，须符合冻结的移动策略
	 * @return 原动作已提交的正式开工回执，绑定实际生产首段
	 */
	MesBatchReworkStartDTO.View startBatch(Long id, String raw, boolean mobile);

    /**
     * 由获派人员提交整套扫码编码，按原工艺节点、设备和冻结寿命用量复核后领用。
     * @param dto 原派工主键和本次扫描的实物编码
     */
    void checkInToolings(MesToolingCheckInDTO dto);

    /**
     * 核对当前工厂原派工的实物领用、使用及完工实扣记录。
     * @param arrangeId 派工主键
     * @return 按工装编码排序的执行明细，尚未领用时为空
     */
    List<MesToolingExecutionEntity> listToolingExecutions(Long arrangeId);

    /**
     * 读取可办理轮次、当前派工状态和各轮真实工装原账，供工站按实际轮次扫码。
     * @param arrangeId 已认证工厂中的派工主键
     * @return 当前轮次和历史领还明细
     */
    MesToolingCheckInDTO.ExecutionScope toolingExecutionScope(Long arrangeId);

    /**
     * 核对原派工已释放的固定用量，沿用原扣减或补记缺失流水。
     * @param arrangeId 当前工厂内已实际完工的拆派任务主键
     */
    void reconcileFixedTooling(Long arrangeId);

    /**
     * 任务开工
     *
     * @param id
     */
    void start(Long id);

    /** 工站开工或复工，锁内核对终端当前选择与原接收工位。 */
    void startAtWorksite(Long id, String worksiteCode);

    /**
     * 从已按租户及工厂读取的原派工获取当前可执行工位，用于现场操作提示。
     * 已接收的派工仅核其实际站，缺实际站或原位置失效时返回空列表。来源读取失败保留异常。
     */
    List<Worksite> executionWorksites(MesTaskArrangeEntity arrange);

    /**
     * 首次开工绑定协议内部入口；来源由领域服务完整核验。
     */
    void startWithMaterialSources(Long id, List<Long> feedIds);

    List<MesTaskExecutionSegmentEntity> listExecutionSegments(Long arrangeId);

    /**
     * 关闭
     *
     * @param id
     */
    void close(Long id);

    /**
     * 完工
     *
     * @param id
     */
    void finish(Long id);

    /**
     * 查询批返工实际派工的未报余额或已提交完工凭证。
     * @param id 同厂实际派工主键
     * @param actionId 要恢复的原完工 UUID，空值读取当前状态
     * @return 当前资格、正式原回执或无对应原件时的空值
     */
    MesBatchReworkFinishDTO.View readBatchFinish(Long id, String actionId);

    /**
     * 原派工员工结束已全部报工的返工批次，待复检产出同时冻结。
     * @param id 同厂实际派工主键
     * @param raw 原完工及原首次实际开工动作
     * @param mobile 是否经由受信的移动完工入口
     * @return 正式完工和首段结束回执
     */
    MesBatchReworkFinishDTO.View finishBatch(Long id, String raw, boolean mobile);

    /**
     * 按当前工厂、工位和设备办理开机或完成已开始的换模。
     *
     * @param dto 原派工或换型执行账，以及现场点检结果
     * @return 本次办理结果。实际新增记录时返回记录主键，重复开机返回已在运行
     */
    MesDevicePowerReceipt deviceStart(DeviceCheckTaskStartDto dto);

    /**
     * 明确开始换型；实际组织/观察实名核对，已有活动账必须从只读入口恢复。
     * 原号只能重放同设备、工位及原账号，不能用新原号冒充另一条活动账。
     */
    MesChangeoverExecutionEntity beginChangeover(MesChangeoverStartDTO dto);

    /**
     * 明确有据取消本地计时，不代表撤销TPM/MDM已发生的物理换模；普通关窗不得调用。
     */
    void cancelChangeover(MesChangeoverCancelDTO dto);
}
