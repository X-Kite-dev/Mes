package com.kitex.mom.mes.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.IService;
import com.kitex.mom.mes.dto.MesWarehouseFeedLeftDTO;
import com.kitex.mom.mes.dto.MesWarehouseFeedUsageDTO;
import com.kitex.mom.mes.dto.MesWorkOrderFeedDTO;
import com.kitex.mom.mes.dto.MesWarehouseUseDTO;
import com.kitex.mom.mes.entity.MesWarehouseFeedEntity;

import java.util.List;

/**
 * 投料及实际耗用领域服务；写动作分别遵循原库存出生或原生产事务，不提供余额裸改入口。
 */
public interface MesWarehouseFeedService extends IService<MesWarehouseFeedEntity> {

	/**
	 * 分页读取当前实际工厂的投料与使用状态，按原单位精确计算未耗量。
	 * @param page 原行页码、每页行数
	 * @param keyword 可选物料、批次或业务单号片段
	 * @param usageState 可选 UNUSED、PARTIAL、USED、HAS_WITHDRAWAL、WITHDRAWN 或 UNKNOWN
	 * @return 同组织且满足使用状态的投料原行
	 */
	IPage<MesWarehouseFeedUsageDTO> usagePage(Page<MesWarehouseFeedUsageDTO> page, String keyword, String usageState);


    /** 按准确工单号读取当前租户、工厂的投料批次，保留实际物料、单位及原投料主键。 */
    IPage<MesWarehouseFeedEntity> pageForWorkOrder(Page<MesWarehouseFeedEntity> page, String taskCode);

	/** 在同一工单的投料页回读原绑定与工位余额，替代投料同时按冻结需求单位核账。 */
	IPage<MesWorkOrderFeedDTO> workOrderBalances(Page<MesWarehouseFeedEntity> page, String taskCode);

    /**
     * pad投料接口
     */
    Boolean saveFeed(MesWarehouseFeedEntity mesWarehouseFeed);

    /**
     * 退料
     *
     * @param mesWarehouseFeed
     */
    void feedBack(MesWarehouseFeedEntity mesWarehouseFeed);

    /**
     * 在原合格报工事务内精确耗用实际投料，保存原GOOD逐来源分配及必要回读。
     *
     * <p>只允许当前报告的GOOD数量，不接组合总量；调用者须保留原父工单锁和完整生产门。
     * 不再次出库，不改变原不良耗用、倒冲或冲销协议。</p>
     *
     * @param useDTO 当前真实GOOD报告及原派工快照，不能由外部接口直接指示余额变动
     */
    void use(MesWarehouseUseDTO useDTO);

    /**
     * 查询投料列表
     *
     * @return
     */
    List<MesWarehouseFeedLeftDTO> queryTaskFeedList(MesWarehouseFeedLeftDTO query);

    /**
     * 余料列表
     *
     * @param pageParam
     * @param query
     * @return
     */
    IPage<MesWarehouseFeedLeftDTO> queryLeftPage(Page<MesWarehouseFeedLeftDTO> pageParam, MesWarehouseFeedLeftDTO query);
}
