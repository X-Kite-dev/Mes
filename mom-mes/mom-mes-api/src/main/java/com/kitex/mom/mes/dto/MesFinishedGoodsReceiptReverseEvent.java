package com.kitex.mom.mes.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import cn.hutool.json.JSONUtil;
import com.kitex.common.core.exception.CheckedException;
import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * WMS成品实物红冲事件。
 *
 * <p>V1表示历史整笔撤销；V2表示WMS已经冻结精确库存行和数量的批次/SN部分撤销。
 * V1 至 V3 按原入库报工来源的剩余净额稳定 FIFO 释放，并为每个事件保存
 * 不可变反向明细。V3 追加原通知在本次红冲前的累计量，保证同一通知按原顺序释放。V4 同时冻结实际扣减的库存行及条码，可核实逐件报工。事件由WMS源事务冻结，通过Outbox重试并由MES永久回执确认。</p>
 */
@Data
@Accessors(chain = true)
public class MesFinishedGoodsReceiptReverseEvent {
    /** 冻结消息的协议版本，1 为整次撤销，2 支持库存行部分红冲，3 增加前序回冲累计量，4 增加实物行。 */
    private Integer version;
    /** WMS 红冲单的永久投递号，重试沿用原号。 */
    private String eventId;
    /** 冻结事件的 SHA-256 指纹。 */
    private String fingerprint;
    /** 原 WMS 成品红冲单主键。 */
    private Long correctionId;
    /** 实收所属的 WMS 成品入库通知主键。 */
    private Long wmsNoticeId;
    /** 原 MES 入库申请号，用于核对入库回执与串行受理。 */
    private String sourceMesInboundRequestId;
    /** 原 MES 入库申请的冻结指纹。 */
    private String sourceRequestFingerprint;
    /** 仓库复核时冻结的实物依据指纹。 */
    private String evidenceFingerprint;
    /**
     * FULL_RECEIPT/PARTIAL_BATCH/SN_EXACT/MIXED_EXACT；V1事件可为空。
     */
    private String reversalMode;
    /** 本次红冲的正数量，使用原通知的物料基本单位。 */
    private BigDecimal reverseQuantity;
    /** V3 原通知执行本次红冲前的累计红冲量，非负，单位同本次红冲。 */
    private BigDecimal previousReversedQuantity;
    /** V4 实际扣减的库存行，按库存主键排序；旧事件缺省。 */
    private List<StockLine> stockLines;

    /** 仓库提交并经复核的红冲原因。 */
    private String reason;
    /** 提出红冲的作业员编码。 */
    private String applicantCode;
    /** 批准执行的复核人编码。 */
    private String reviewerCode;
    /** 原入库业务所在工厂。 */
    private String factoryCode;
    /** 仓库实际红冲时间。事件指纹以毫秒计算，传输需保留该精度，兼容旧整秒报文。 */
    @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd HH:mm:ss[.SSS]")
    private LocalDateTime executedTime;

    /** 核对两个岗位、来源和数量后，按对应协议版本计算可供重投复核的事件指纹。 */
    public String calculateFingerprint() {
        if (version == null || version < 1 || version > 4
                || blank(eventId) || correctionId == null
                || wmsNoticeId == null || blank(sourceMesInboundRequestId)
                || blank(sourceRequestFingerprint) || sourceRequestFingerprint.length() != 64
                || blank(evidenceFingerprint) || evidenceFingerprint.length() != 64
                || reverseQuantity == null || reverseQuantity.signum() <= 0 || blank(reason)
                || blank(applicantCode) || blank(reviewerCode) || Objects.equals(applicantCode, reviewerCode)
                || blank(factoryCode) || executedTime == null) {
            throw new CheckedException("成品实物红冲事件来源、数量、岗位或指纹不完整");
        }
        if (version >= 2
                && !("FULL_RECEIPT".equals(reversalMode) || "PARTIAL_BATCH".equals(reversalMode)
                || "SN_EXACT".equals(reversalMode) || "MIXED_EXACT".equals(reversalMode))) {
            throw new CheckedException("成品实物红冲事件缺少有效红冲模式");
        }
        if (version >= 3 && (previousReversedQuantity == null || previousReversedQuantity.signum() < 0)) {
            throw new CheckedException("成品红冲缺少原通知前序累计量");
        }
        if (version < 4 && stockLines != null) {
            throw new CheckedException("旧版成品红冲事件不能附加未签名的实物行");
        }
        try {
            List<Object> factsValue = Integer.valueOf(1).equals(version)
                    ? Arrays.asList(version, eventId, correctionId, wmsNoticeId,
                    sourceMesInboundRequestId, sourceRequestFingerprint, evidenceFingerprint,
                    reverseQuantity.stripTrailingZeros().toPlainString(), reason, applicantCode,
                    reviewerCode, factoryCode, executedTime)
                    : Arrays.asList(version, eventId, correctionId, wmsNoticeId,
                    sourceMesInboundRequestId, sourceRequestFingerprint, evidenceFingerprint,
                    reversalMode, reverseQuantity.stripTrailingZeros().toPlainString(), reason, applicantCode,
                    reviewerCode, factoryCode, executedTime);
            if (version >= 3) {
                factsValue = new ArrayList<>(factsValue);
                factsValue.add(previousReversedQuantity.stripTrailingZeros().toPlainString());
            }
            if (version == 4) {
                validateStockLines(stockLines, reverseQuantity);
                factsValue.add(stockLines.stream().map(line -> Arrays.asList(line.getStockId(),
                        line.getBillDetailId(), line.getBarcode(), line.getQuantity().stripTrailingZeros().toPlainString()))
                        .toList());
            }
            String facts = JSONUtil.toJsonStr(factsValue);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(facts.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    /** 单行对应 WMS 批准的原库存和入库明细，数量按原通知的物料基本单位。 */
    @Data
    @Accessors(chain = true)
    public static class StockLine {
        /** 被扣减的原库存主键。移库后与首次入库库存主键可以不同。 */
        private Long stockId;
        /** 该库存追溯到的原入库单明细主键。 */
        private Long billDetailId;
        /** 仓库实际记录的单件码；未逐件扫码时为空。 */
        private String barcode;
        /** 本行批准红冲的数量，必须为正。 */
        private BigDecimal quantity;
    }

    /** WMS 提交前核验当前所选实物能否归入原申请。检查成功不占用余额。 */
    @Data
    @Accessors(chain = true)
    public static class SourceCheck {
        /** 原 MES 入库申请号。 */
        private String requestId;
        /** 原 MES 入库回执指纹。 */
        private String fingerprint;
        /** 实收所在工厂。 */
        private String factoryCode;
        /** WMS 原通知此前累计已红冲数量。 */
        private BigDecimal previousQuantity;
        /** 待申请的本次红冲总量。 */
        private BigDecimal quantity;
        /** 按库存主键排列的拟红冲实物行。 */
        private List<StockLine> stockLines;
    }

    /** 校验冻结清单有序、库存行唯一、数量守恒，避免重投时换行或截断实物。 */
    public static void validateStockLines(List<StockLine> lines, BigDecimal quantity) {
        if (lines == null || lines.isEmpty() || lines.size() > 10000 || quantity == null || quantity.signum() <= 0) {
            throw new CheckedException("成品红冲缺少完整实物行及数量");
        }
        long previousId = 0;
        BigDecimal sum = BigDecimal.ZERO;
        for (StockLine line : lines) {
            if (line == null || line.getStockId() == null || line.getStockId() <= previousId
                    || line.getBillDetailId() == null || line.getBillDetailId() <= 0
                    || line.getQuantity() == null || line.getQuantity().signum() <= 0
                    || (line.getBarcode() != null && (line.getBarcode().isBlank() || line.getBarcode().length() > 500))) {
                throw new CheckedException("红冲实物行的库存、原入库明细、条码或数量无效");
            }
            previousId = line.getStockId();
            sum = sum.add(line.getQuantity());
        }
        if (sum.compareTo(quantity) != 0) {
            throw new CheckedException("实物行累计数量与本次红冲总量不符");
        }
    }

    private boolean blank(String value) {
        return value == null || value.isBlank();
    }

    /** MES 已受理的原件，用于 WMS 投递确认及各岗位按原单回查。 */
    @Data
    @Accessors(chain = true)
    public static class Receipt {
        /** WMS 红冲单的永久投递号，重试沿用原号。 */
        private String eventId;
        /** 冻结事件的 SHA-256 指纹。 */
        private String fingerprint;
        /** 原 WMS 成品红冲单主键。 */
        private Long correctionId;
        /** 实收所属的 WMS 成品入库通知主键。 */
        private Long wmsNoticeId;
        /** 原 MES 入库申请号，用于核对入库回执与串行受理。 */
        private String sourceMesInboundRequestId;
        /** MES 正向入库回执的主键。 */
        private Long mesReceiptId;
        /** 原 MES 生产工单主键。 */
        private Long mesTaskId;
        /** 受理红冲的原 MES 生产工单编码。 */
        private String mesTaskCode;
        /** 本次经 MES 确认的红冲数量，按原通知基本单位。 */
        private BigDecimal reversedQuantity;
        /** 原入库业务所在工厂。 */
        private String factoryCode;
        /** MES 登记本次红冲的确认时间。 */
        private LocalDateTime acceptedTime;

        /** 核对本次红冲的冻结身份、实回数量，以及可追溯的 MES 工单、原入库回执和确认时间。 */
        public boolean matches(MesFinishedGoodsReceiptReverseEvent event) {
            return event != null && Objects.equals(eventId, event.getEventId())
                    && Objects.equals(fingerprint, event.getFingerprint())
                    && Objects.equals(correctionId, event.getCorrectionId())
                    && Objects.equals(wmsNoticeId, event.getWmsNoticeId())
                    && Objects.equals(sourceMesInboundRequestId, event.getSourceMesInboundRequestId())
                    && Objects.equals(factoryCode, event.getFactoryCode())
                    && reversedQuantity != null && event.getReverseQuantity() != null
                    && reversedQuantity.signum() > 0 && reversedQuantity.compareTo(event.getReverseQuantity()) == 0
                    && mesReceiptId != null && mesReceiptId > 0 && mesTaskId != null && mesTaskId > 0
                    && mesTaskCode != null && !mesTaskCode.isBlank() && acceptedTime != null;
        }
    }
}
