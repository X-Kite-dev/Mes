package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.experimental.Accessors;

/** 普通流转卡过站原件及本工序当前数量，所有数量均按原报工单位返回十进制文本。 */
@Data
@Accessors(chain = true)
@Schema(description = "流转卡过站数量核对")
public class MesTravelerPassBalanceDTO {
	/** 同一租户、工厂内选中的原过站记录主键。 */
	private String passId;
	/** 原工单号。 */
	private String taskCode;
	/** 当前工序任务编码。 */
	private String produceTaskCode;
	/** 原过站使用的规范流转卡码。 */
	private String transferCode;
	/** 成功过站关联的原合格报工主键。 */
	private String reportId;
	/** 原合格报工冻结的基本单位，历史记录未冻结时可空。 */
	private String reportUnit;

	/** 过站时原派工的班次编码，旧凭证未采集时为空。 */
	@Schema(description = "报工时的派工班次编码")
	private String reportedShiftCode;

	/** 过站时原派工的班次名称，后续更名仍保留原值。 */
	@Schema(description = "报工时的派工班次名称")
	private String reportedShiftName;

	/** 过站前冻结的该卡余额，首绑或旧快照可能没有记录。 */
	private String availableBefore;
	/** 该次成功过站的原报工量。 */
	private String passedQuantity;
	/** 当前直接前序共同放行且原卡首绑可承载的数量。 */
	private String suppliedQuantity;
	/** 本卡在本实际工序全部普通轮次有效合格量。 */
	private String effectiveGoodQuantity;
	/** 本卡在本实际工序已登记的不良数量。 */
	private String defectQuantity;
	/** 当前前序限额减本序有效合格及不良后的有符号账面差额。 */
	private String balanceQuantity;
	/** 首工序或当前原件不足以对账时的业务原因。 */
	private String balanceNote;
}
