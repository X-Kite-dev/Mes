package com.kitex.mom.qms.dto;

import com.kitex.mom.qms.entity.QmsBadInfoDetailEntity;
import com.kitex.mom.qms.entity.QmsBadInfoEntity;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** QMS发布的分类决定与原冻结正文，供MES执行及原号恢复。 */
@Data
public class QmsMesCaseDecision {
    private QmsBadInfoEntity ncr;
    private QmsBadInfoDetailEntity detail;

    /** QMS持久化的决策原文，MES沿该正文办理执行和独立验证。 */
    @Schema(description = "原分类决策冻结正文，旧在途毫秒格式保留")
    private String decisionSnapshot;
}
