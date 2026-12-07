package com.kitex.mom.mdm.dto;

import java.math.BigDecimal;
import java.util.List;

/** 逐件返工在新完工轮次的工装寿命结算合同。实际用量及旧扣减来源由 MES 权威记录确定。 */
public final class MdmReworkToolingUsageDTO {

    private MdmReworkToolingUsageDTO() {
    }

    /**
     * @param arrangeId 当前实际派工主键
     * @param completionVersion 旧完工退回后开始的正数完工轮次
     * @param reportId 已提交的本轮逐件报工主键
     */
    public record Command(String arrangeId, int completionVersion, String reportId) {
    }

    /**
     * @param arrangeId 当前实际派工主键
     * @param completionVersion 领用对应的正数完工轮次
     */
    public record FixedQuery(String arrangeId, int completionVersion) {
    }

    /**
     * @param arrangeId 已核实的派工主键
     * @param completionVersion 该派工当前待领用的正数完工轮次
     * @param lines 已在原工序入账的固定工装明细
     */
    public record FixedReceipt(String arrangeId, int completionVersion, List<Line> lines) {
    }

    /**
     * @param arrangeId 本次结算的实际派工主键
     * @param completionVersion 本次结算的正数完工轮次
     * @param reportId 本次权威逐件报工主键
     * @param requestId 本轮变动用量的永久业务原号，固定用量见各自明细里的原号
     * @param lines 按当前轮次核对的实物明细，含固定原账与本轮实际变动扣减
     */
    public record Receipt(String arrangeId, int completionVersion, String reportId, String requestId, List<Line> lines) {
    }

    /**
     * @param toolingCode 当前组织中已核对的实物工装编码
     * @param usage 寿命记账量，采用该工装寿命单位；固定行显示原扣量，零值代表本轮实际无需扣减
     * @param sourceRequestId 实际扣减流水原号，无扣减时为空
     * @param sourceArrangeCode 原实际承担派工编码，无扣减时为空
     * @param ledgerId 实际寿命扣减流水主键，无扣减时为空
     * @param bookedThisAttempt 本轮是否承担正数扣减，同号重取仍保留本轮承担事实
     */
    public record Line(String toolingCode, BigDecimal usage, String sourceRequestId, String sourceArrangeCode,
            String ledgerId, boolean bookedThisAttempt) {
    }
}
