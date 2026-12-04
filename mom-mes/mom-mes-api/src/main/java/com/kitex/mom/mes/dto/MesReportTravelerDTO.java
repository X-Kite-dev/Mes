package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * 来源计划下，所选末序普通流转卡的报工原件及此前的同卡过站。
 * @param tenantId 原租户主键文本
 * @param factoryCode 原工厂编码
 * @param taskId 原生产工单主键文本
 * @param taskCode 生产工单号
 * @param requestId MES 接单请求号
 * @param operationId 末序任务主键文本
 * @param reportId 所选报工主键文本
 * @param transferCode 报工使用的规范卡码
 * @param scannedCode 报工当时的原扫描标识，历史未记可空
 * @param timingAcceptedAt 报工时服务器接受时刻，历史未记可空
 * @param timingEvidenceJson 报工保存的时间规则原证据，未配置或未保存时可空
 * @param selected 本笔唯一匹配的成功过站；历史凭证不足时为空
 * @param earlier 严格早于本笔的同工单、同卡普通成功过站，按时间及主键倒序
 * @param beforePassId 下一页的排他游标，无后页时为空
 * @param note 历史凭证或排序时间不足时的原因
 */
@Schema(description = "末序流转卡的原过站与交班履历")
public record MesReportTravelerDTO(String tenantId, String factoryCode, String taskId, String taskCode, String requestId,
		String operationId, String reportId, String transferCode, String scannedCode, String timingAcceptedAt,
		String timingEvidenceJson, Pass selected, List<Pass> earlier, String beforePassId, String note) {

	/**
	 * @param passId 成功过站主键文本
	 * @param reportId 当次关联的原报工主键，历史未记可空
	 * @param operationCode 当次工序任务编码
	 * @param routeName 当时记录的工序名称
	 * @param arrangeCode 原派工编码
	 * @param shiftCode 过站快照中的班次编码
	 * @param shiftName 过站快照中的班次名称
	 * @param operator 过站记录上的操作人姓名，缺姓名时用操作人工号
	 * @param station 当次实际过站工位
	 * @param checkedAt 过站判定时刻，历史未记可空
	 * @param quantity 本次原过站量的十进制文本
	 * @param unit 与本次过站匹配的原报工单位，缺证据时为空
	 * @param snapshotNote 原班次快照损坏时的提示；不影响同卡其他过站
	 */
	public record Pass(String passId, String reportId, String operationCode, String routeName, String arrangeCode,
			String shiftCode, String shiftName, String operator, String station, String checkedAt, String quantity,
			String unit, String snapshotNote) {
	}
}
