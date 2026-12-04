package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.StrUtil;
import com.kitex.mom.mes.entity.MesReportMaterialConsumeEntity;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.entity.MesWarehouseFeedEntity;

import java.util.Objects;

/** 核对合格报工、原耗料分配与实际投料的身份，供纠正预览和锁行执行共同使用。 */
final class MesReportFeedCorrectionSource {

    private MesReportFeedCorrectionSource() {
    }

    /**
     * 返回首项来源差异；一致时返回空。历史投料可缺工单、工序辅助字段，
     * 仍须由同组织的原派工、投料主键和实际物料定位，批次及条码按原实物核对。
     */
    static String issue(MesTaskReportEntity report, MesReportMaterialConsumeEntity consume,
                        MesWarehouseFeedEntity feed) {
        String origin = "耗料分配 " + consume.getId() + " 对应的原投料 " + consume.getFeedId();
        if (feed == null || !Objects.equals(feed.getId(), consume.getFeedId())
                || !Objects.equals(report.getTenantId(), consume.getTenantId())
                || !Objects.equals(report.getTenantId(), feed.getTenantId())
                || !Objects.equals(report.getFactoryCode(), consume.getFactoryCode())
                || !Objects.equals(report.getFactoryCode(), feed.getFactoryCode())) {
            return origin + " 无法在原报工租户和工厂内核实";
        }
        if (!Objects.equals(report.getId(), consume.getReportId())
                || !Objects.equals(report.getRequestId(), consume.getReportRequestId())
                || !Objects.equals(report.getArrangeCode(), consume.getArrangeCode())
                || !Objects.equals(report.getArrangeCode(), feed.getArrangeCode())
                || conflictsWhenRecorded(feed.getTaskCode(), report.getTaskCode())
                || conflictsWhenRecorded(feed.getProduceTaskCode(), report.getProduceTaskCode())) {
            return origin + " 与原报告或派工归属不一致";
        }
        if (!Objects.equals(consume.getMatCode(), feed.getMatCode())
                || !Objects.equals(StrUtil.emptyToNull(consume.getMatBatch()), StrUtil.emptyToNull(feed.getMatBatch()))
                || !Objects.equals(StrUtil.emptyToNull(consume.getMatBarcode()), StrUtil.emptyToNull(feed.getMatBarcode()))) {
            return origin + " 的物料、批次或条码与原耗料记录不一致";
        }
        return null;
    }

    private static boolean conflictsWhenRecorded(String recorded, String expected) {
        return StrUtil.isNotBlank(recorded) && !Objects.equals(recorded, expected);
    }
}
