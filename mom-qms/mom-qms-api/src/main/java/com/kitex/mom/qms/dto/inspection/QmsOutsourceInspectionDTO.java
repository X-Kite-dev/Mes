package com.kitex.mom.qms.dto.inspection;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** WMS 正式委外实收逐笔登记与原件判定回读的接口合同。 */
public final class QmsOutsourceInspectionDTO {

	private QmsOutsourceInspectionDTO() {
	}

	/**
	 * @param flowId WMS 已实收并隔离的原流水主键，按文本传输
	 * @param standardId 当前组织已发布的来料检验标准主键，可由后台按认证或物料选用
	 * @param samplePopulation 实际抽样总体的样本单位数，单件原件固定为一
	 * @param inspectionNum 标准要求报检时确定的取样数，其余规则留空
	 */
	@Schema(description = "委外实收原件的来料检验登记参数")
	public record Register(String flowId, String standardId, Integer samplePopulation, Integer inspectionNum) {
	}

	/**
	 * @param warehouseCode 当前实际工厂原仓编码
	 * @param flowIds 待核的本仓 WMS 实收流水主键，每次最多两百条
	 */
	@Schema(description = "按原仓和实际流水回读委外质检")
	public record Lookup(String warehouseCode, List<String> flowIds) {
	}

	/**
	 * @param tenantId 原件及任务所属租户主键
	 * @param factoryCode 原实收工厂编码
	 * @param warehouseCode 原实收仓库编码
	 * @param flowId WMS 原实收流水主键
	 * @param orderId WMS 原委外申请主键
	 * @param stockId 源流水创建的实际隔离库存主键
	 * @param taskId QMS 原来料质检任务主键
	 * @param status 检验中 INSPECTING、判定合格 QUALIFIED 或判定不合格 REJECTED
	 * @param quantity 原流水实收数量，按十进制文本传输
	 * @param unit 原实收数量使用的物料基本单位
	 * @param decidedAt 实际质检人签发终判的业务时间，待判时为空
	 */
	@Schema(description = "委外实收原件质检的永久凭证")
	public record Proof(String tenantId, String factoryCode, String warehouseCode, String flowId, String orderId,
			String stockId, String taskId, String status, String quantity, String unit, String decidedAt) {
	}
}
