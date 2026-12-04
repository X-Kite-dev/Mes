package com.kitex.mom.mes.process.impl;

import cn.hutool.core.date.DateUtil;
import cn.hutool.core.util.StrUtil;
import com.kitex.admin.api.feign.RemoteParamService;
import com.kitex.common.security.service.MomUser;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mdm.feign.RemoteMaterialService;
import com.kitex.mom.mes.dto.MesTaskReportResult;
import com.kitex.mom.mes.dto.MesTaskReportVO;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.enums.QualityQuantityStatusEnum;
import com.kitex.mom.mes.enums.ReportModeEnum;
import com.kitex.mom.mes.process.AbstractProcessOperation;
import com.kitex.mom.mes.service.MesWarehouseFeedService;
import com.kitex.mom.mes.service.MesWarehouseLiveStockService;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;

/**
 * 数量报工实现
 *
 * @author kitex
 * @since 2025-03-25
 */
@Component
public class QuantityProcessOperation extends AbstractProcessOperation {

    public QuantityProcessOperation(MesWarehouseLiveStockService liveStockService, RemoteParamService remoteParamService, RemoteMaterialService matService, MesWarehouseFeedService feedService) {
        super(liveStockService, remoteParamService, matService, feedService);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public MesTaskReportResult execute(MesTaskReportVO params) {
        MomUser currentUser = SecurityUtils.getUser();
        // 实现数量报工逻辑
        // 1. 验证参数
        if (Objects.isNull(params.getPassNum())) {
            throw new RuntimeException("报工数量不能为空");
        }
        if (StrUtil.isEmpty(params.getMatCode())) {
            throw new RuntimeException("物料编码不能为空");
        }
        // 3. 更新报工状态
        MesTaskReportEntity report = createReport(params, currentUser);
        // 4. 返回处理结果
        boolean reinspection = params.getTask() != null && "REWORK".equals(params.getTask().getResourceType())
                && QualityQuantityStatusEnum.PENDING.name().equals(params.getQualityQuantityStatus());
        String reportMessage = operatorName(params, currentUser) + "于"
                + DateUtil.format(report.getReportTime(), "yyyy-MM-dd HH:mm:ss") + "进行数量报工，"
                + (reinspection ? "待复检数量为：" : "合格数量为：") + report.getReportNum();
        return new MesTaskReportResult().setReport(report).setReportMessage(reportMessage);
    }

    @Override
    public ReportModeEnum getMode() {
        return ReportModeEnum.QUANTITY;
    }
}
