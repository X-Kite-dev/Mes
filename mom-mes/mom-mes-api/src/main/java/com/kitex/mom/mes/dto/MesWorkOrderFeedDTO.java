package com.kitex.mom.mes.dto;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.kitex.mom.mes.entity.MesWarehouseFeedEntity;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;

/**
 * 计划及生产岗位查看的一笔工单投料。沿用原分页接口的扁平字段及数量类型。
 *
 * @param feed 在同一查询中读取的组织、来源、原投料、已用及已入账撤料量
 * @param demandBalance 实际替代投料按需求单位折算的余额，主料行为空
 */
@Schema(description = "工单投料批次与剩余量")
public record MesWorkOrderFeedDTO(@JsonUnwrapped MesWarehouseFeedEntity feed,
		MesFeedDemandBalanceDTO demandBalance) {

	/** 兼容只读取原投料记录的调用。 */
	public MesWorkOrderFeedDTO(MesWarehouseFeedEntity feed) {
		this(feed, null);
	}

    /** 同一行原单位的账面未耗量，零表示已用尽或已撤尽，无法核量时为空。 */
    @Schema(description = "扣除实耗及已入账撤料的工位余额，按原单位返回十进制文本")
    public String getRemaining() {
        BigDecimal remaining = feed.remainingQuantity();
        return remaining == null ? null : remaining.toPlainString();
    }
}
