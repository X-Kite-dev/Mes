package com.kitex.mom.mes.dto;

import com.kitex.mom.mes.entity.MesMaterialReceiptEntity;
import com.kitex.mom.mes.entity.MesWarehouseMaterialInBillEntity;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.util.List;

/**
 * 领料岗位在同一 MES 快照中核对的一笔发料和全部签收、冲销操作。
 *
 * @param notice 本组织该领料单的原收料通知，含实物单位、需求物料、替代比和当前净收量
 * @param operations 按办理时间及主键升序返回的原操作，仅含交接字段
 */
@Schema(description = "领料单分批发料与签收履历")
public record MesPickingHandoverDTO(MesWarehouseMaterialInBillEntity notice, List<MesMaterialReceiptEntity> operations) {

    /**
     * 从 WMS 正式出库行回读的配送事实，数量均使用该行的实物单位。
     *
     * @param outDetailId 原 WMS 出库明细主键
     * @param required 原出库是否要求配送，当时未要求的历史出库没有配送数量
     * @param taskNo WMS 配送任务号
     * @param state 原任务阶段，从待派到正常到达或差异核销
     * @param targetSiteCode 派单后指定的目标工位
     * @param issued 原出库实发数量
     * @param delivered 工位正常到达数量
     * @param recovered 差异核销后追回并送达的数量
     */
    @Schema(description = "原出库行的实发与配送")
    public record Delivery(Long outDetailId, boolean required, String taskNo, String state, String targetSiteCode,
            BigDecimal issued, BigDecimal delivered, BigDecimal recovered) {
    }
}
