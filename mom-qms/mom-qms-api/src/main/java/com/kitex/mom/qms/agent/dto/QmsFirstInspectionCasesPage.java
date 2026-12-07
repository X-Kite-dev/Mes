package com.kitex.mom.qms.agent.dto;

import com.kitex.mom.qms.entity.QmsBadInfoEntity;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 当前首检的质量处置单页。
 * @param tenantId 受检工单所属租户主键，文本保留精度
 * @param factoryCode 实际检验工厂
 * @param taskId 原过程检验任务主键
 * @param workOrder 原生产工单号
 * @param operation 原工序任务号
 * @param requestId MES 原报检请求号
 * @param observedAt 此次读取 QMS 的时间
 * @param current 当前页，从一开始
 * @param total 匹配的质量处置单数
 * @param records 本页原单和未验证关闭数量
 */
public record QmsFirstInspectionCasesPage(String tenantId, String factoryCode, String taskId, String workOrder,
        String operation, String requestId, LocalDateTime observedAt, int current, long total, List<Item> records) {

    /**
     * @param original 现行 QMS 原单；办理时沿用原状态、权限和数量
     * @param unclosedQty 同一原案的数量减已验证关闭数量，缺数、历史关闭或数量异常时为空
     */
    public record Item(QmsBadInfoEntity original, String unclosedQty) {

        /** 原单数量按精确小数核算，不把未记录或历史迁移数据当成零。 */
        public static Item from(QmsBadInfoEntity ncr) {
            var total = ncr.getNum();
            var closed = ncr.getClosedNum();
            String quantity = null;
            if (total != null && closed != null && closed.signum() >= 0 && total.compareTo(closed) >= 0
                    && !"LEGACY_CLOSED".equals(ncr.getStatus())) {
                quantity = total.subtract(closed).stripTrailingZeros().toPlainString();
            }
            return new Item(ncr, quantity);
        }
    }
}
