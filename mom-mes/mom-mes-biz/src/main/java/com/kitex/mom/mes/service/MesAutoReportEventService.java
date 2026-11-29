package com.kitex.mom.mes.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.IService;
import com.kitex.mom.mes.dto.MesAutoReportEventDTO;
import com.kitex.mom.mes.dto.MesAutoReportResultDTO;
import com.kitex.mom.mes.dto.MesAutoReportRetryDTO;
import com.kitex.mom.mes.entity.MesAutoReportEventEntity;

/** 在当前组织受理设备事件，并按原采集号或报工原件核对处理结果。 */
public interface MesAutoReportEventService extends IService<MesAutoReportEventEntity> {
    /**
     * 按授权工厂分页读取事件。可按原报工主键、已归属派工及状态组合筛选。
     * @param page 台账页码和每页笔数
     * @param query 业务筛选条件，组织以当前身份为准
     * @return 按采集时间与原件主键倒序排列的台账
     */
    default IPage<MesAutoReportEventEntity> queryPage(Page<MesAutoReportEventEntity> page, MesAutoReportEventEntity query) {
        return queryPage(page, query, null);
    }

    /**
     * 在原分页条件内核对指定派工的采集与实际报工。未指定派工且未报工的事件只能凭来源号或设备查找。
     * @param page 台账分页
     * @param query 原有精确筛选条件，其中 arrangeCode 仅匹配实际报工归属
     * @param relatedArrangeCode 可空，匹配设备原始指定派工或实际报工派工
     * @return 当前租户与授权工厂的事件，每笔原事件只出现一次
     */
    IPage<MesAutoReportEventEntity> queryPage(Page<MesAutoReportEventEntity> page, MesAutoReportEventEntity query,
                                              String relatedArrangeCode);

    MesAutoReportResultDTO accept(MesAutoReportEventDTO command);

    MesAutoReportResultDTO receipt(MesAutoReportEventDTO command);

    MesAutoReportResultDTO retry(MesAutoReportRetryDTO command);
}
