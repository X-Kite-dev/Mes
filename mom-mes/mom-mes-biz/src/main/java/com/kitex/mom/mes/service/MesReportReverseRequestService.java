package com.kitex.mom.mes.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.IService;
import com.kitex.mom.mes.dto.MesReportReverseRequestDTO;
import com.kitex.mom.mes.entity.MesReportReverseRequestEntity;

/**
 * 报工冲销申请、异岗复核与永久履历服务。
 */
public interface MesReportReverseRequestService extends IService<MesReportReverseRequestEntity> {
    IPage<MesReportReverseRequestEntity> pageRequests(Page<MesReportReverseRequestEntity> page,
                                                      MesReportReverseRequestEntity query);

    MesReportReverseRequestDTO.Evidence preview(Long reportId, String correctionMode);

    MesReportReverseRequestDTO.Detail detail(Long requestId);

    MesReportReverseRequestEntity submit(MesReportReverseRequestDTO.SubmitCommand command);

    /** 冻结完工后的逐件撤回。普通审批或已结审批返回空并沿原复核。 */
    MesReportReverseRequestDTO.RecallExecution preparePieceRecall(MesReportReverseRequestDTO.ReviewCommand command);

    /** 只在原 QMS 已确定开检且撤回未受理时结束原审批，未知结果返回空。 */
    MesReportReverseRequestEntity settlePieceRecallRefusal(MesReportReverseRequestDTO.ReviewCommand command);

    MesReportReverseRequestEntity review(MesReportReverseRequestDTO.ReviewCommand command);

    MesReportReverseRequestEntity withdraw(MesReportReverseRequestDTO.WithdrawCommand command);
}
