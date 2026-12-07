package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

/** 真实路线节点模具的穴位布局维护与原工程冻结合同。 */
public final class MesRouteMoldCavityDTO {

	private MesRouteMoldCavityDTO() {
	}

	/** 模具物理位置，按实际布局顺序排列。 */
	@Data
	public static class Cavity {

		/** 原模具标注的穴位编码，同一布局内唯一。 */
		@Schema(description = "实际穴位编码")
		private String code;

		/** 当前工程方案启用该穴，停用穴在布局中保留。 */
		@Schema(description = "当前工程方案启用")
		private Boolean enabled;
	}

	/** 工程发布时冻结的真实布局，保留原工单快照的 Bean 反序列化合同。 */
	@Data
	public static class Layout {

		/** 原模具绑定的实际布局版本。 */
		@Schema(description = "工程布局版本")
		private int revision;

		/** 发布版本的全部穴位及启用状态。 */
		@Schema(description = "工程发布冻结的穴位清单")
		private List<Cavity> cavities;
	}

	/**
	 * 对当前实际绑定的编辑命令。
	 *
	 * @param routeNodeCode 读取布局时的稳定路线节点
	 * @param moldCode 当时读取的真实模具编码
	 * @param expectedRevision 编辑基于的原修订号，初次维护为 0
	 * @param cavities 保留顺序的全部穴位，空清单表示清除当前工程草案的逐穴布局
	 */
	public record Edit(String routeNodeCode, String moldCode, Integer expectedRevision, List<Cavity> cavities) {
	}

	/**
	 * 从真实绑定读取的当前布局及乐观并发版本。
	 *
	 * @param bindingId 实际绑定主键文本，保持完整 Long 精度
	 * @param routeNodeCode 实际稳定路线节点
	 * @param moldCode 实际绑定模具
	 * @param graphRevision 实际父路线图版本，以文本交付避免 Long 精度丢失
	 * @param revision 当前已保存的布局版本
	 * @param cavities 当前布局，未维护或已清除时为空清单
	 */
	public record State(String bindingId, String routeNodeCode, String moldCode, String graphRevision,
			int revision, List<Cavity> cavities) {
	}
}
