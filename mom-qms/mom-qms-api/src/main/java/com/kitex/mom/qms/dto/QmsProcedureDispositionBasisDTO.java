package com.kitex.mom.qms.dto;

/**
 * 质检员查看的工序检验任务处置依据，数量按原任务计数。
 * @param contractVersion 处置依据协议
 * @param tenantId 任务所属租户主键文本
 * @param factoryCode 当前授权工厂
 * @param actorId 读取依据的人员主键文本
 * @param taskId 原工序检验任务主键文本
 * @param mode EVENT 为正式事件来源，LEGACY 为历史任务
 * @param eligible 能否按当前事件继续办理接受处置
 * @param reason 无法继续办理的原因
 * @param total 送检总量
 * @param handled 累计已处置量
 * @param usable 累计可用量，含已确认的质量放行或让步接收
 * @param remaining 原任务尚待处置量
 * @param eventId 最新正式事件主键文本，无正式依据时可空
 * @param fingerprint 当前事件指纹，提交须按原值校验
 * @param result 原质量判定
 */
public record QmsProcedureDispositionBasisDTO(
        String contractVersion,
        String tenantId,
        String factoryCode,
        String actorId,
        String taskId,
        String mode,
        boolean eligible,
        String reason,
        Integer total,
        Integer handled,
        Integer usable,
        Integer remaining,
        String eventId,
        String fingerprint,
        String result) {

    /**
     * @param sourceRequestId 经 QMS 创建事件核实的 MES 原报检请求号
     * @param stage 原任务的首检、中检或末检阶段
     * @param basis 任务级数量和当前处置资格
     */
    public record FromReport(String sourceRequestId, String stage, QmsProcedureDispositionBasisDTO basis) {
    }
}
