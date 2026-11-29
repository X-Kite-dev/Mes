package com.kitex.mom.mdm.dto;

import lombok.Data;

import java.math.BigDecimal;

/** 单件工装在原业务请求下的寿命扣减回执。 */
@Data
public class MdmToolingUsageResultDTO {
    /** 当前租户工厂内本次扣减的实物编码。 */
    private String toolingCode;

    /** 此笔实际扣减量，使用该件工装定义的寿命单位。 */
    private BigDecimal usage;

    /** 完成此笔扣减时的累计已用量，同号重试取原流水快照。 */
    private BigDecimal usedLife;

    /** 当前设计寿命扣除本笔扣后累计量；未设上限或主档已删除时为空。 */
    private BigDecimal remainingLife;

    /** 按当前主档预警阈值核对本笔扣后余寿，主档已删除时为空。 */
    private Boolean warning;

    /** 同号重取原扣减时为真。 */
    private Boolean duplicated;
}
