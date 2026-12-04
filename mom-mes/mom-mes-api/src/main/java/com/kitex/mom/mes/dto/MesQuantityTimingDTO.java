package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * 数量派工的在线核时结果。无需实物标识，正式报工时由 MES 重新核验。
 *
 * @param tenantId 派工所属租户，十进制主键原文
 * @param factoryCode 派工所属工厂
 * @param arrangeId 所选派工主键原文
 * @param arrangeCode 所选派工单号
 * @param taskCode 原生产工单号
 * @param operationCode 目标工序任务号
 * @param checkedAt 数据库本次核对时刻，沿用业务本地时间
 * @param windows 各条冻结规则的来源、允许窗口和判定；未配置时为空列表
 * @param dispatchPaused 核对时目标派工是否暂停
 * @param lateReview 超时后的延期办理边界，无超时时为空
 */
@Schema(description = "按本人数量派工核对报工时限")
public record MesQuantityTimingDTO(String tenantId, String factoryCode, String arrangeId, String arrangeCode,
        String taskCode, String operationCode, String checkedAt, List<MesTravelerTimingDTO.Window> windows,
        boolean dispatchPaused, MesTravelerTimingDTO.LateReview lateReview) {
}
