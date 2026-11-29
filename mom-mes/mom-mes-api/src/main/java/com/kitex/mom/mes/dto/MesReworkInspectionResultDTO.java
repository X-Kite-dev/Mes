package com.kitex.mom.mes.dto;

import lombok.Data;
import lombok.experimental.Accessors;

/**
 * QMS返工复检结论回传MES，用于按数量解除隔离或转拒绝。
 */
@Data
@Accessors(chain = true)
public class MesReworkInspectionResultDTO {

    /** 原质量处置下发至 MES 时生成的返工请求号。 */
    private String requestId;

    /** 完工后建立的独立复检任务主键，与检验类型共同确定 QMS 来源。 */
    private Long qmsTaskId;

    /** 原返工协调单的检验类型，PROCEDURE 为工序检，PRODUCT 为成品检。 */
    private String inspectionType;

    /** QMS 当前检验或处置结论，如 QUALIFIED、UN_QUALIFIED、RELEASE、RECEIVE、EXEMPTION。 */
    private String result;

    /** 本次复检任务覆盖的产品件数。 */
    private Integer totalNum;

    /** 本复检任务累计允许流转的件数，包含已批准的让步接收或紧急放行。 */
    private Integer usableNum;

    /** 累计已处置的件数，含可用和拒绝数量。 */
    private Integer handleNum;

    /** QMS 登记的处置方式，存在多种时以逗号分隔。 */
    private String handleResult;
}
