package com.kitex.mom.mes.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.kitex.mom.mes.dto.GanttResultDTO;
import com.kitex.mom.mes.dto.RouteProcessDTO;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;

import java.util.List;

/**
 * 生产工序任务单
 *
 * @author kitex
 * @since 2025-05-06
 */
public interface MesProduceTaskService extends IService<MesProduceTaskEntity> {

    /**
     * 查询列表
     *
     * @param query
     * @return
     */
    List<MesProduceTaskEntity> queryList(MesProduceTaskEntity query);

    /**
     * 查询当前授权组织的原工序进度，保留冻结工序和未知数量。
     *
     * @param taskCode 完整生产工单号
     * @param taskId 调用方已核的原工单主键，可空
     * @param sourceTenant 调用方已核原工单租户，可空
     * @param sourceFactory 调用方已核原工单工厂，可空
     * @return 按路线顺序排列的原工序及数量进度
     */
    List<RouteProcessDTO> queryProcessList(String taskCode, String taskId, String sourceTenant, String sourceFactory);


    /**
     * 查询甘特图
     *
     * @param query
     * @return
     */
    GanttResultDTO getGanttList(MesProduceTaskEntity query);

}
