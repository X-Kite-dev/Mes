package com.kitex.mom.wms.agent.model;

import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** 库内移动对账合同。对外库存主键与数量使用文本，浏览器无需转换精度。 */
public final class WmsMoveBalance {

    /** 内部合同保留取证时刻的小数秒，独立于通用页面日期的秒级显示格式。 */
    private static final String SNAPSHOT_TIME = "uuuu-MM-dd'T'HH:mm:ss.SSSSSSSSS";

    private WmsMoveBalance() {
    }

    /** 由原调查冻结事实构造，数量是取证时的实物量。批次为空表示原物料未记录批次。 */
    public record Query(@NotBlank String factoryCode, @Positive @NotNull Long stockId,
                        @NotBlank String warehouseCode, @NotBlank String siteCode,
                        @NotBlank String materialCode, String batch, @NotBlank String unit,
                        @NotNull @PositiveOrZero BigDecimal originalQty, @NotNull @JsonFormat(pattern = SNAPSHOT_TIME) LocalDateTime observedAt) {
    }

    /**
     * 当前租户、工厂和仓库内同一条来源扣减与目标入账。
     *
     * @param id 移动明细的永久主键
     * @param billNo 正式单号，历史未登记时可空
     * @param sourceId 实际扣减库存行主键，历史未登记时可空
     * @param targetId 实际入账库存行主键，历史未登记时可空
     * @param oldSite 实际移出库位，历史未登记时可空
     * @param newSite 实际移入库位，历史未登记时可空
     * @param material 移动实物的物料编码
     * @param batch 移动实物的批次，无批次时为空
     * @param unit 移动实物的库存单位
     * @param qty 按原调查库存取证口径投影的移动量，用于余量计算
     * @param movedAt 实际移动单过账时间，历史未登记时可空
     * @param documentQty 按第 478 节的精度投影出的移动单数量，用于单据展示和回执核对，无有效数量时为空
     */
    public record Move(Long id, String billNo, Long sourceId, Long targetId, String oldSite, String newSite,
                       String material, String batch, String unit, BigDecimal qty, LocalDateTime movedAt,
                       BigDecimal documentQty) {
    }

    /** 活动行或逻辑归档行的原始库存记录。 */
    public record Stock(Long id, String site, String material, String batch, String unit,
                        BigDecimal qty, String deleted) {
    }

    /** 每一库存行独立核对，差额为实存减应存。归档行的活动实存为零。 */
    public record Position(String stockId, String site, boolean archived, String expected, String actual,
                           String difference) {
    }

    /**
     * 移动记录主键唯一定位这次移库，单号允许一单多行。单据数量与时间保留原凭证精度。
     *
     * @param id 移动明细主键，以长整数文本传输
     * @param billNo 正式单号，历史未登记时可空
     * @param sourceId 实际扣减库存行主键，以长整数文本传输，历史未登记时可空
     * @param targetId 实际入账库存行主键，以长整数文本传输，历史未登记时可空
     * @param oldSite 实际移出库位，历史未登记时可空
     * @param newSite 实际移入库位，历史未登记时可空
     * @param qty 按库存单位的移动单数量，以十进制文本传输，无有效数量时为空
     * @param movedAt 实际移动单过账时间，历史未登记时可空
     */
    public record Transfer(String id, String billNo, String sourceId, String targetId, String oldSite,
                           String newSite, String qty, @JsonFormat(pattern = SNAPSHOT_TIME) LocalDateTime movedAt) {
    }

    /**
     * 本租户、工厂和仓库内经原移动和反向移动复核的正式复位回执。
     *
     * @param originalMoveId 已复位的原移动明细主键，以长整数文本传输
     * @param originalBillNo 原移动单号，历史未登记时可空
     * @param reversalMoveId 正式反向移动明细主键，以长整数文本传输
     * @param reversalBillNo 反向移动正式单号
     * @param currentStockId 本次复位实际扣减的库存主键，可能由后续移动复位重新产生
     * @param reversalStockId 回原库位后新建的库存主键
     * @param requestId 复位作业的永久请求原号
     * @param qty 实际复位数量，按对账库存单位的十进制文本传输
     * @param appliedAt 数据库登记正式复位过账成功的时间
     */
    public record Reversal(String originalMoveId, String originalBillNo, String reversalMoveId, String reversalBillNo,
                           String currentStockId, String reversalStockId, String requestId, String qty,
                           @JsonFormat(pattern = SNAPSHOT_TIME) LocalDateTime appliedAt) {
    }

    /**
     * 仅完整取证时给出汇总实存量。未核实的实存量保留为空。
     * 正式复位回执随本次移库明细返回。回执证据不可用时为空，已查询且无相关回执时为空数组。
     */
    public record Evidence(String tenantId, String factoryCode, String warehouseCode, String stockId, String unit,
                           @JsonFormat(pattern = SNAPSHOT_TIME) LocalDateTime observedAt, LocalDateTime checkedAt, String status, String originalQty,
                           String sourceRemaining, String destinationRemaining, List<Position> positions,
                           List<Transfer> transfers, List<String> issues, List<Reversal> reversals) {
    }
}
