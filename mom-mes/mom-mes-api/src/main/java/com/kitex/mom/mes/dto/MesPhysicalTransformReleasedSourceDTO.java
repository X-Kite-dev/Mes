package com.kitex.mom.mes.dto;

import java.util.List;

/**
 * 已核定放行实物再次转换可用的目标派工及分页。身份和单据编码保持精确文本。
 */
public final class MesPhysicalTransformReleasedSourceDTO {

	private MesPhysicalTransformReleasedSourceDTO() {
	}

	/**
	 * 同厂同物料、已开工且原工程适用当前放行实物的实际派工。
	 *
	 * @param arrangeId 目标派工主键
	 * @param arrangeCode 目标派工号
	 * @param taskId 目标生产工单主键
	 * @param taskCode 目标生产工单号
	 * @param produceTaskId 目标工序任务主键
	 * @param produceTaskCode 目标工序任务号
	 * @param processCode 主数据工序编码
	 * @param routeNodeCode 原工程路线的稳定节点编码
	 * @param worksiteCode 派工实际开工工位
	 * @param materialCode 目标派工及放行实物的同一物料编码
	 * @param unit 原生库存及目标工艺投入单位
	 * @param outputPolicyVersion 目标派工原冻结计量政策版本
	 * @param operationType 原冻结动作，SPLIT 或 REBATCH
	 */
	public record ArrangeOption(String arrangeId, String arrangeCode, String taskId, String taskCode,
								String produceTaskId, String produceTaskCode, String processCode, String routeNodeCode,
								String worksiteCode, String materialCode, String unit, String outputPolicyVersion,
								String operationType) {
	}

	/**
	 * 目标派工查询页。原冻结工程需要逐条复核，当前结果少于页容量仍可能有下一页。
	 *
	 * @param records 本页已验证的目标派工
	 * @param page 实际当前页，从一开始
	 * @param hasMore 是否还有后续候选待核对
	 */
	public record ArrangeOptions(List<ArrangeOption> records, int page, boolean hasMore) {
	}
}
