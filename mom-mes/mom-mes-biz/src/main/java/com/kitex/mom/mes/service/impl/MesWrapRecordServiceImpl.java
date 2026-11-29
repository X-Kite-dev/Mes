package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.entity.MesWrapRecordEntity;
import com.kitex.mom.mes.mapper.MesTaskReportMapper;
import com.kitex.mom.mes.mapper.MesWrapRecordMapper;
import com.kitex.mom.mes.service.MesWrapRecordService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 包装装箱扫码记录
 *
 * @author kitex
 * @since 2025-04-01
 */
@Service
@RequiredArgsConstructor
public class MesWrapRecordServiceImpl extends ServiceImpl<MesWrapRecordMapper, MesWrapRecordEntity> implements MesWrapRecordService {

    private final MesTaskReportMapper reports;

    /** {@inheritDoc} */
    @Override
    public void loadRepackModes(List<MesWrapRecordEntity> records, String factory) {
        var sources = MesBoxReportSources.load(reports, TenantContextHolder.getTenantId(), factory,
                records.stream().map(MesWrapRecordEntity::getReportId).toList());
        for (MesWrapRecordEntity row : records) {
            var source = MesBoxReportSources.forRecord(sources, row);
            MesTaskReportEntity report = source == null ? null : sources.get(row.getReportId());
            row.setSource(source);
            row.setSourceReportMode(report == null ? null : report.getReportMode());
            row.setRepackHoldReason(repackHoldReason(row, report));
        }
    }

    /**
     * 质检退回后，拆出余量仍表示物理数量。包装内容行没有逐件质检分配，整笔有效产出足量放行后才可重组。
     * 无报工主键的旧箱继续按旧整行规则办理；已记原报工的行须核实来源、状态和质量数量。
     */
    private String repackHoldReason(MesWrapRecordEntity row, MesTaskReportEntity report) {
        if (row.getReportId() == null) {
            return null;
        }
        if (report == null) {
            return "装箱行与原报工来源不一致，请核对原箱";
        }
        if (!"EFFECTIVE".equals(report.getStatus())) {
            return "原报工已失效或状态待核";
        }
        var balance = MesReportOutputBalance.read(report);
        if (balance.effective() == null || balance.effective().signum() <= 0 || balance.released() == null) {
            return "原报工的有效量与质量余额待核";
        }
        if (!balance.fullyReleased()) {
            return "原报工尚未足量放行，请核对待判量和判退量";
        }
        return null;
    }

    /** {@inheritDoc} */
    @Override
    public void loadBoxReportSources(List<MesWrapRecordEntity> records, String factory) {
        var sources = MesBoxReportSources.load(reports, TenantContextHolder.getTenantId(), factory,
                records.stream().map(MesWrapRecordEntity::getReportId).toList());
        for (MesWrapRecordEntity row : records) {
            row.setSource(MesBoxReportSources.forRecord(sources, row));
        }
    }

    /**
     * 删除
     *
     * @param id
     */
    @Override
    public void removeData(Long id) {
        throw new CheckedException("装箱明细不能直接删除，请通过报工冲销恢复库存、物料和生产数量");
    }
}
