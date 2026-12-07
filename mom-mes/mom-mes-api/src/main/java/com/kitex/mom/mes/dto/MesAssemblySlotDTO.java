package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.experimental.Accessors;

import java.util.List;

/** 生产执行模板装配槽位选择和派工冻结的对外合同。 */
public final class MesAssemblySlotDTO {

	private MesAssemblySlotDTO() {
	}

	/** 当前组织、产品和稳定节点上可选择的正式工程及精确顶层BOM行。 */
	public record Options(
			@Schema(description = "当前认证租户ID文本") String tenantId,
			@Schema(description = "当前实际授权工厂") String factoryCode,
			@Schema(description = "当前数据库已启用装配执行保护") boolean executionReady,
			@Schema(description = "当前产品和路线的发布工程候选") List<ReleaseOption> releases,
			@Schema(description = "本次指定版本的适用顶层BOM行；未指定版本时为空数组") List<LineOption> lines) {
	}

	/** MDM发布候选的精确工程和根BOM身份。 */
	public record ReleaseOption(
			@Schema(description = "MDM发布工程ID文本") String engineeringReleaseId,
			@Schema(description = "已发布工程数字版本号") Integer engineeringVersion,
			@Schema(description = "已发布顶层BOM的ID文本") String bomId,
			@Schema(description = "BOM业务版本") String bomVersion) {
	}

	/** 一个可选的顶层序列化组件需求，容量来自BOM与当前节点较小的整件用量。 */
	public record LineOption(
			@Schema(description = "精确BOM组件行ID文本") String bomLineId,
			@Schema(description = "原组件需求物料编码") String materialCode,
			@Schema(description = "原BOM物料名称") String materialName,
			@Schema(description = "组件实际原生单位") String unit,
			@Schema(description = "每件总成可配置槽位数，最多50") int slotCapacity,
			@Schema(description = "当前批准且适用的同单位、一对一替代物料编码") List<String> allowedSubstituteMaterialCodes) {
	}

	/** 实际派工采用的永久装配依据，执行时禁止从今日主数据重新计算。 */
	@Data
	@Accessors(chain = true)
	public static class Frozen {

		/** 装配槽位不可变快照协议版本。 */
		@Schema(description = "装配槽位快照协议版本")
		private String version;

		/** 原工单真实MDM发布工程ID文本。 */
		@Schema(description = "原发布工程ID文本")
		private String engineeringReleaseId;

		/** 原发布工程关联的精确根BOM身份。 */
		@Schema(description = "原根BOM ID文本")
		private String bomId;

		/** 根BOM业务版本，例如V2。 */
		@Schema(description = "原根BOM业务版本")
		private String bomVersion;

		/** 当前实际派工的路线稳定节点，独立于可复用主工序号。 */
		@Schema(description = "当前实际路线稳定节点")
		private String routeNodeCode;

		/** 同一总成在此节点的每个独立安装位置。 */
		@Schema(description = "冻结的装配位置集合")
		private List<Slot> slots;
	}

	/** 单件总成在当前稳定节点的一个可追溯安装位置。 */
	@Data
	@Accessors(chain = true)
	public static class Slot {

		/** 同一节点的稳定位置编码，报工和追溯以它关联安装事实。 */
		@Schema(description = "同一实际节点唯一的装配位置编码")
		private String slotCode;

		/** 实施工艺定义的部位名称，用于现场区分同料不同部位。 */
		@Schema(description = "操作员可识别的位置名称")
		private String slotName;

		/** 根BOM实际组件行ID文本，多个槽位可引用同一行的整件容量。 */
		@Schema(description = "根BOM原组件明细行ID文本")
		private String bomLineId;

		/** 此位置在单件完工放行前必须有真实组件。 */
		@Schema(description = "是否为本件报工前必须安装的位置")
		private boolean required;

		/** BOM行原需求物料编码，替代不会改写原需求。 */
		@Schema(description = "原BOM需求物料编码")
		private String materialCode;

		/** 当前槽位每件数量1使用的原生物料单位。 */
		@Schema(description = "原组件单位，每槽安装一件")
		private String unit;

		/** 此槽在冻结时合法的一对一同单位替代料；空数组只接受原需求物料。 */
		@Schema(description = "冻结替代物料编码集合，空数组只接受原主料")
		private List<String> allowedSubstituteMaterialCodes;
	}
}
