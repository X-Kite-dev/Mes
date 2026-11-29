package com.kitex.mom.mes.dto;

import cn.hutool.json.JSONUtil;
import com.kitex.common.core.exception.CheckedException;
import lombok.Data;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;

/**
 * WMS生产退料实收事件。
 *
 * <p>事件只描述WMS已经记账的累计实收及已受控申报的差异，不以通知量冒充实收量。</p>
 */
@Data
@Accessors(chain = true)
public class MesMaterialReturnReceiptEvent {

    private Integer version;
    private String eventId;
    private String fingerprint;
    private Long returnRequestId;
    private Long wmsNoticeId;
    private Long wmsInBillId;
    private String wmsInBillNo;
    private String factoryCode;
    private BigDecimal expectedQuantity;
    private BigDecimal receiptQuantity;
    private BigDecimal cumulativeReceivedQuantity;
    private BigDecimal shortageQuantity;
    private BigDecimal overageQuantity;
    private Boolean finalReceipt;
    private String receiptStatus;
    private LocalDateTime receiptTime;
    /** V2 冻结的退库通知原序列号。 */
    private String expectedPieceBarcode;
    /** 原仓储入库流水确认的实收单件码；未收或历史批量回执为空。 */
    private String receivedPieceBarcode;
    /** 对应已记账的 WMS 入库流水主键，按原文传输，零实收为空。 */
    private String receivedPieceFlowId;

    /** 按协议校验数量和来源；旧版回执保留原摘要，整件回执还冻结实际仓储流水。 */
    public String calculateFingerprint() {
        boolean piece = Integer.valueOf(2).equals(version);
        if ((!piece && !Integer.valueOf(1).equals(version)) || eventId == null || eventId.isBlank()
                || returnRequestId == null || wmsNoticeId == null || factoryCode == null || factoryCode.isBlank()
                || expectedQuantity == null || expectedQuantity.signum() <= 0
                || receiptQuantity == null || receiptQuantity.signum() < 0
                || cumulativeReceivedQuantity == null || cumulativeReceivedQuantity.signum() < 0
                || shortageQuantity == null || shortageQuantity.signum() < 0
                || overageQuantity == null || overageQuantity.signum() < 0
                || finalReceipt == null || receiptStatus == null || receiptStatus.isBlank() || receiptTime == null) {
            throw new CheckedException("生产退料实收事件来源或数量不完整");
        }
        if (cumulativeReceivedQuantity.compareTo(expectedQuantity) > 0
                || shortageQuantity.compareTo(expectedQuantity.subtract(cumulativeReceivedQuantity)) != 0) {
            throw new CheckedException("生产退料实收事件数量不守恒");
        }
        if (piece) {
            boolean received = cumulativeReceivedQuantity.compareTo(BigDecimal.ONE) == 0;
            if (expectedPieceBarcode == null || expectedPieceBarcode.isBlank() || expectedQuantity.compareTo(BigDecimal.ONE) != 0
                    || receiptQuantity.compareTo(cumulativeReceivedQuantity) > 0
                    || (!received && cumulativeReceivedQuantity.signum() != 0)
                    || (receiptQuantity.signum() != 0 && receiptQuantity.compareTo(BigDecimal.ONE) != 0)
                    || (received && (!Objects.equals(expectedPieceBarcode, receivedPieceBarcode)
                    || receivedPieceFlowId == null || !receivedPieceFlowId.matches("[1-9][0-9]{0,18}")))
                    || (!received && (receivedPieceBarcode != null || receivedPieceFlowId != null))) {
                throw new CheckedException("单件退库实收量与原码、仓储入库流水不一致");
            }
        } else if (expectedPieceBarcode != null || receivedPieceBarcode != null || receivedPieceFlowId != null) {
            throw new CheckedException("普通退料事件不能附加单件实收凭证");
        }
        try {
            var values = new java.util.ArrayList<Object>(Arrays.asList(version, eventId, returnRequestId, wmsNoticeId,
                    wmsInBillId, wmsInBillNo, factoryCode, number(expectedQuantity), number(receiptQuantity),
                    number(cumulativeReceivedQuantity), number(shortageQuantity), number(overageQuantity),
                    finalReceipt, receiptStatus, receiptTime));
            if (piece) {
                values.addAll(Arrays.asList(expectedPieceBarcode, receivedPieceBarcode, receivedPieceFlowId));
            }
            String facts = JSONUtil.toJsonStr(values);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(facts.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private String number(BigDecimal value) {
        return value == null ? null : value.stripTrailingZeros().toPlainString();
    }

    @Data
    @Accessors(chain = true)
    public static class Receipt {
        private String eventId;
        private String fingerprint;
        private Long returnRequestId;
        private Long wmsNoticeId;
        private String factoryCode;
        private BigDecimal cumulativeReceivedQuantity;
        private BigDecimal shortageQuantity;
        private BigDecimal overageQuantity;
        private String receiptStatus;
        private String readinessFeedbackStatus;
        private LocalDateTime acceptedTime;
        /** 原仓储入库流水确认的实收单件码；未收或历史批量回执为空。 */
        private String receivedPieceBarcode;
        /** 对应已记账的 WMS 入库流水主键，按原文传输，零实收为空。 */
        private String receivedPieceFlowId;

        /** 对照原事件核对已受理的申请、来源、数量和实收实物。 */
        public boolean matches(MesMaterialReturnReceiptEvent event) {
            return event != null && Objects.equals(eventId, event.getEventId())
                    && Objects.equals(fingerprint, event.getFingerprint())
                    && Objects.equals(receivedPieceBarcode, event.getReceivedPieceBarcode())
                    && Objects.equals(receivedPieceFlowId, event.getReceivedPieceFlowId())
                    && Objects.equals(returnRequestId, event.getReturnRequestId())
                    && Objects.equals(wmsNoticeId, event.getWmsNoticeId())
                    && Objects.equals(factoryCode, event.getFactoryCode());
        }
    }
}
