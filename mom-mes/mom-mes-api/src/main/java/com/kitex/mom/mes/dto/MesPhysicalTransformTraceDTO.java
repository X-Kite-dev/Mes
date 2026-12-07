package com.kitex.mom.mes.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/** 在制品实际库存行的转换凭证和完整投入产出关系。主键、数量及当量使用文本传输。 */
public final class MesPhysicalTransformTraceDTO {

	/**
	 * 放行子库存的真正出生链。数量指本次放行原量，可用量指这条实际库存当前余量。
	 * @param outputSpecKey 联产输出使用的永久规格，旧放行原件为空
	 * @param equivalentUnit 原联产的共同当量单位
	 * @param equivalentQuantity 本次实际放行原量折算的共同当量，当前耗用不改变该值
	 */
	public record ReleasedOrigin(String stockId, String outputId, String executionId, String materialCode,
			String unit, String identifier, String batch, String quantity, String birthFlowId, String qualityCaseId,
			String qualityReleaseReceiptId, String availableQuantity, String warehouseCode, String siteCode,
			String objectType, String locationCode,
			@JsonInclude(JsonInclude.Include.NON_NULL) String outputSpecKey,
			@JsonInclude(JsonInclude.Include.NON_NULL) String equivalentUnit,
			@JsonInclude(JsonInclude.Include.NON_NULL) String equivalentQuantity) {
	}

	/** 精确库存只读查询，旧库或无转换放行关系时保留各自状态。 */
	public record ReleasedTrace(String status, String stockId, ReleasedOrigin origin) {
	}

	private MesPhysicalTransformTraceDTO() {
	}

	/**
	 * 当前实物库存摘要，可查看已经投入用完的原库存。
	 *
	 * @param stockId 原线边在制库存主键
	 * @param identifier 当前标识，数量模式的库存可为空
	 * @param materialCode 物料编码
	 * @param unit 当前库存的计量单位
	 * @param quantity 以库存单位表示的当前余额
	 * @param outputId 本库存由转换产生时的永久输出主键
	 * @param archived 库存已按业务结清归档
	 */
	public record Stock(String stockId, String identifier, String materialCode, String unit, String quantity,
			String outputId, boolean archived) {
	}

	/**
	 * 查询所选库存参与的实际转换。AVAILABLE 的空结果表示无转换凭证，UNAVAILABLE 表示库目录缺失。
	 *
	 * @param status 实际转换目录状态
	 * @param stockId 原线边在制库存主键
	 * @param identifier 当前标识，数量模式的库存可为空
	 * @param materialCode 物料编码
	 * @param unit 当前库存计量单位
	 * @param quantity 当前库存余额
	 * @param records 当前页同一库存的实际转换
	 * @param total 该库存关联的转换记录数，目录未部署时为空
	 */
	public record StockTrace(String status, String stockId, String identifier, String materialCode, String unit,
			String quantity, List<ExecutionSummary> records, Long total) {
	}

	/**
	 * 转换永久主账摘要。关系相对于当前选中的库存判定。
	 *
	 * @param executionId 转换执行主账主键
	 * @param requestId 操作的永久原号
	 * @param operationType 拆分、汇合、转批或拆板
	 * @param relation INPUT 为本次投入，OUTPUT 为本次产生的库存
	 * @param appliedTime 原转换入账时间
	 * @param materialCode 原投入物料编码
	 * @param inputUnit 投入计量单位
	 * @param outputUnit 输出和来源分配当量的计量单位
	 * @param inputQuantity 本次实际投入量
	 * @param goodQuantity 本次合格输出量，联产采用共同当量
	 * @param ngQuantity 本次隔离待判输出量，联产采用共同当量
	 * @param scrapQuantity 本次报废输出量，联产采用共同当量
	 * @param equivalentUnit 联产共同守恒单位，旧协议省略
	 */
	public record ExecutionSummary(String executionId, String requestId, String operationType, String relation,
			String appliedTime, String materialCode, String inputUnit, String outputUnit, String inputQuantity,
			String goodQuantity, String ngQuantity, String scrapQuantity,
			@JsonInclude(JsonInclude.Include.NON_NULL) String equivalentUnit) {
	}

	/**
	 * 本次转换的直接投入，与实际出库流水相互印证。
	 *
	 * @param inputId 投入永久行主键
	 * @param stockId 实际扣减库存主键
	 * @param sourceReportId 原生产报工主键。直接来源是质量放行时为空
	 * @param identifier 实际投入时的条码，数量模式可为空
	 * @param quantity 本次实际投入量
	 * @param beforeQuantity 扣减前的原库存余额
	 * @param afterQuantity 扣减后的原库存余额
	 * @param outFlowId 实际投入出库流水主键
	 * @param qualityOriginCaseId 放行来源的原不合格案件主键
	 * @param qualityReleaseReceiptId 直接产生该投入库存的放行回执主键
	 * @param sourceBirthFlowId 该投入库存的真实放行流水主键
	 */
	public record Input(String inputId, String stockId, String sourceReportId, String identifier, String quantity,
			String beforeQuantity, String afterQuantity, String outFlowId,
			@JsonInclude(JsonInclude.Include.NON_NULL) String qualityOriginCaseId,
			@JsonInclude(JsonInclude.Include.NON_NULL) String qualityReleaseReceiptId,
			@JsonInclude(JsonInclude.Include.NON_NULL) String sourceBirthFlowId) {
	}

	/**
	 * 本次转换的输出，包括按实际事实保存的报废和缺位。
	 *
	 * @param outputId 输出永久行主键
	 * @param outputKey 本次转换内部的输出行键
	 * @param identifier 实际输出标识，缺位时为空
	 * @param objectType 产出对象的类型
	 * @param disposition GOOD 合格，NG 待判，SCRAP 报废，MISSING 缺位
	 * @param positionCode 拆板时的原位置编码，其他动作可为空
	 * @param quantity 本行实际输出量，联产采用本行原生单位，缺位为零
	 * @param resultStockId 合格或待判实物生成的库存主键，报废和缺位为空
	 * @param inFlowId 合格或待判实物的实际入库流水主键，报废和缺位为空
	 * @param outputSpecKey 联产原冻结产出规格，旧协议省略
	 * @param materialCode 联产本行实际产出物料，旧协议沿用原执行物料
	 * @param unit 联产本行的实际计量单位，旧协议沿用原执行输出单位
	 * @param equivalentQuantity 联产本行折合共同守恒单位的数量，旧协议省略
	 */
	public record Output(String outputId, String outputKey, String identifier, String objectType, String disposition,
			String positionCode, String quantity, String resultStockId, String inFlowId,
			@JsonInclude(JsonInclude.Include.NON_NULL) String outputSpecKey,
			@JsonInclude(JsonInclude.Include.NON_NULL) String materialCode,
			@JsonInclude(JsonInclude.Include.NON_NULL) String unit,
			@JsonInclude(JsonInclude.Include.NON_NULL) String equivalentQuantity) {
	}

	/**
	 * 一条实际投入库存与产出之间的永久分配。
	 *
	 * @param allocationId 来源分配永久行主键
	 * @param stockId 实际投入库存主键
	 * @param outputKey 本次转换内部的输出行键
	 * @param quantity 以输出单位表示的来源份额
	 */
	public record Allocation(String allocationId, String stockId, String outputKey, String quantity) {
	}

	/**
	 * 原放行库存对应的上游真实分配份额。
	 *
	 * @param allocationId 上游转换的原持久分配 ID
	 * @param sourceStockId 上游实际扣减的库存 ID
	 * @param sourceReportId 上游原生产报工 ID
	 * @param outFlowId 上游的实际出库流水 ID
	 * @param sourceUnit 上游投入库存单位
	 * @param equivalentQuantity 该份放行使用的上游当量份额
	 */
	public record ReleasedShare(String allocationId, String sourceStockId, String sourceReportId, String outFlowId,
			String sourceUnit, String equivalentQuantity) {
	}

	/**
	 * 再次转换投入的永久质量放行证据。
	 *
	 * @param qualityOriginCaseId 实际原隔离案件
	 * @param qualityReleaseReceiptId 实际产生本投入的异岗放行回执
	 * @param sourceBirthFlowId 放行子库存的真实出生流水
	 * @param sourceExecutionId 上游实际转换
	 * @param sourceOutputId 上游原待判产出
	 * @param sourceOutputStockId 上游产出的实际隔离根库存
	 * @param unit 放行子库存原生单位
	 * @param quantity 本次投入的完整放行实物量
	 * @param equivalentUnit 上游份额的共同当量单位，同物料旧版采用原生单位
	 * @param equivalentQuantity 本份放行在上游的共同当量
	 * @param shares 分配给本次投入的冻结上游份额
	 * @param sourceStockId 实际消耗的放行子库存，多层追溯时返回
	 * @param parent 上一层实际放行投入，最早报工来源没有上一层
	 */
	public record ReleasedInput(String qualityOriginCaseId, String qualityReleaseReceiptId, String sourceBirthFlowId,
			String sourceExecutionId, String sourceOutputId, String sourceOutputStockId, String unit, String quantity,
			String equivalentUnit, String equivalentQuantity, List<ReleasedShare> shares,
			@JsonInclude(JsonInclude.Include.NON_NULL) String sourceStockId,
			@JsonInclude(JsonInclude.Include.NON_NULL) ReleasedInput parent) {
	}

	/**
	 * 当前所选库存确实参与的转换的完整明细。
	 *
	 * @param execution 永久主账摘要
	 * @param inputs 本次直接投入及出库流水
	 * @param outputs 本次全部实际输出及合格库存的入库流水
	 * @param allocations 逐投入到逐输出的完整来源分配
	 * @param releasedInput 放行来源的上游原件，普通转换省略
	 */
	public record ExecutionTrace(ExecutionSummary execution, List<Input> inputs, List<Output> outputs,
			List<Allocation> allocations, @JsonInclude(JsonInclude.Include.NON_NULL) ReleasedInput releasedInput) {
	}
}
