package com.kitex.mom.mes.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.IService;
import com.kitex.mom.mes.dto.MesWrapRepackCommand;
import com.kitex.mom.mes.dto.MesWrapUnpackCommand;
import com.kitex.mom.mes.entity.MesWrapEntity;

import java.math.BigDecimal;

/**
 * 箱码管理
 *
 * @author kitex
 * @since 2025-03-25
 */
public interface MesWrapService extends IService<MesWrapEntity> {

    /**
     * @param mesWrap
     */
    String addData(MesWrapEntity mesWrap);

    /**
     * 分页查询
     *
     * @param pageParam
     * @param query
     * @return
     */
    IPage<MesWrapEntity> queryPage(Page<MesWrapEntity> pageParam, MesWrapEntity query);

    void unpack(MesWrapUnpackCommand command);

    /** 按原申请转移已拆内容，校验质量与入库占用，返回实际目标箱码。 */
    String repack(MesWrapRepackCommand command);

    /** 在原请求号锁内核对工厂、原因及分配，仅读回已办理的目标箱。 */
    MesWrapRepackCommand.Receipt repackReceipt(MesWrapRepackCommand command);

    void registerQuantityPackage(MesWrapEntity wrap, Long reportId, String transferCode, BigDecimal quantity);

}
