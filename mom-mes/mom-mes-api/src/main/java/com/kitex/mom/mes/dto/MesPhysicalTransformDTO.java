package com.kitex.mom.mes.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * 实物转换的来源、投入产出分配及数学预检协议。
 * 所有身份和计量均为文本；预检不登记原号、不写库存，也不是生产放行凭证。
 */
public final class MesPhysicalTransformDTO {

    private MesPhysicalTransformDTO() {
    }

    /**
     * 尚未发布/冻结的计算政策草案；执行阶段必须另读真实冻结政策。
     */
    @Data
    public static class Policy {
        /**
         * 严格政策版本。V1 为同一产出单位，V2 为按工程规格折算的联产预检。
         */
        private String version;
        /**
         * 业务动作：SPLIT、MERGE、REBATCH、DEPANEL。
         */
        private String operationType;
        /**
         * 投入对象：BATCH、SN、TRAVELER、PANEL。
         */
        private String inputObjectType;
        /**
         * V1 的统一产出对象类型，V2 的主产出对象类型。
         */
        private String outputObjectType;
        /**
         * 与原库存一致的投入单位。
         */
        private String inputUnit;
        /**
         * 全部来源分配、公用守恒合计使用的单位。V2 的实物数量另有规格实际单位。
         */
        private String outputUnit;
        /**
         * 一投入单位对应的产出当量；文本精确小数，不构成工程换算许可。
         */
        private String equivalenceFactor;
        /**
         * 是否允许投入保留真实余量；单件SN始终不可部分投入。
         */
        private Boolean partialInputAllowed;
        /**
         * 面板完整位置集合；非拆板动作必须为空。
         */
        private List<String> positionCodes;

		/** 联产允许的正式规格键与计量规则，旧政策省略。 */
		@JsonInclude(JsonInclude.Include.NON_NULL)
		private List<OutputSpecification> outputSpecifications;
    }

	/** 联产预检的工程规格。其计量、物料和位置均由同一政策承载。 */
	@Data
	public static class OutputSpecification {
		/** 工程版本内唯一规格键。 */
		private String outputSpecKey;
		/** 产出角色，取 PRIMARY、CO_PRODUCT、BY_PRODUCT 或 RESIDUAL。 */
		private String role;
		/** 本规格真实产出物料编码。 */
		private String materialCode;
		/** 本规格实物计量单位。 */
		private String unit;
		/** 本规格实物形态，取 BATCH、SN 或 TRAVELER。 */
		private String objectType;
		/** 一实物单位对应的共同当量，精确十进制文本。 */
		private String equivalenceFactor;
		/** 工程跨单位换算记录 ID，同单位为空字符串。 */
		private String unitConversionId;
		/** DIRECT 可直接判合格；INSPECTION 的实物须待判或记终态。 */
		private String qualityMode;
		/** 拆板时本规格实际负责的位置集合，拆分时为空。 */
		private List<String> positionCodes;
	}

    /**
     * 纯计算预检的完整原正文，不是永久执行命令。
     */
    @Data
    public static class Plan {
        /**
         * 客户端观察的租户ID，只与实际上下文比对。
         */
        private String expectedTenantId;
        /**
         * 客户端观察的工厂，只比对、不设置服务端工厂。
         */
        private String expectedFactoryCode;
        /**
         * 客户端观察的本人ID，只与实际认证比对。
         */
        private String expectedActorUserId;
        /**
         * 严格JSON政策草案文本；不能用于直接放行库存事务。
         */
        private String policyDraft;
        /**
         * 精确来源行、观察指纹和本次投入量。
         */
        private List<Input> inputs;
        /**
         * 完整输出及位置/合格、报废、缺位声明。
         */
        private List<Output> outputs;
        /**
         * 每一真实投入到每一输出的当量分配，不允许重复边。
         */
        private List<Allocation> allocations;
        /**
         * 人工填写的业务原因，保留原文而不静默清洗。
         */
        private String reason;
    }

    /**
     * 精确投入行；不是按物料/批次选择FIFO候选。
     */
    @Data
    public static class Input {
        /**
         * 当前实物库存主键文本。
         */
        private String stockId;
        /**
         * 来源接口交付的完整事实SHA-256。
         */
        private String expectedFingerprint;
        /**
         * 本次投入量，使用真实原库存单位。
         */
        private String quantity;
    }

    /**
     * 实物输出或面板缺位；缺位不产生标识或库存。
     */
    @Data
    public static class Output {
        /**
         * 本正文内唯一输出键，供精确分配引用。
         */
        private String outputKey;
        /**
         * 扫描/确认的新规范标识；MISSING必须为空，不生成虚假SN。
         */
        private String identifier;
        /**
         * 与政策一致的输出对象类型。
         */
        private String objectType;
        /**
         * 产出实物数量文本。V1 使用共同当量单位，V2 使用该规格单位。SN 为 1，缺位为 0。
         */
        private String quantity;
        /**
         * GOOD 为合格库存，NG 为待判隔离实物，SCRAP 为终态报废，MISSING 为零量缺位。
         */
        private String disposition;
        /**
         * 板位编码；非拆板动作必须为空。
         */
        private String positionCode;

		/** 联产预检所选工程规格键。旧预检和永久命令省略。 */
		@JsonInclude(JsonInclude.Include.NON_NULL)
		private String outputSpecKey;
    }

    /**
     * 同一投入/输出组合只能有一条正量当量边。
     */
    @Data
    public static class Allocation {
        /**
         * 真实投入库存主键，与inputs精确一致。
         */
        private String stockId;
        /**
         * 正文内真实非缺位输出键。
         */
        private String outputKey;
        /**
         * 分配当量文本，使用统一outputUnit。
         */
        private String quantity;
    }

    /**
     * 当前范围内真实来源的完整标量事实与已知阻断原因。
     */
    @Data
    public static class SourceFact {
        /**
         * 当前精确库存主键。
         */
        private String stockId;
        /**
         * 冻结原报工主键。正式质量放行子库存采用独立放行回执作为直接来源。
         */
        private String sourceReportId;
		/**
		 * 仅放行来源携带原实物对象，实际取该笔放行原产出。普通来源沿真实报工模式。
		 */
		@JsonInclude(JsonInclude.Include.NON_NULL)
		private String physicalObjectType;
        /**
         * 原报工真实工单编码。
         */
        private String taskCode;
        /**
         * 原库存的实物码；空值保持原历史，不补造SN。
         */
        private String identifier;
        /**
         * 实际物料编码。
         */
        private String materialCode;
        /**
         * 实际物料计量单位。
         */
        private String unit;
        /**
         * 当前库存量文本。
         */
        private String quantity;
        /**
         * 原报工冻结的实际模式；不拿当前模板补造历史。
         */
        private String reportMode;
        /**
         * 当前同实物标识的完整正量库存主键；不能只挑其中一行伪装整件。
         */
        private List<String> peerStockIds;
        /**
         * 完整库存及关联原报工/派工标量事实JSON。
         */
        private String factSnapshot;
        /**
         * MES_PHYSICAL_SOURCE_V1|factSnapshot的SHA-256。
         */
        private String fingerprint;
        /**
         * 当前已知来源检查通过，不等于完整实物转换执行资格。
         */
        private Boolean sourceChecksPassed;
        /**
         * 独立质量、原来源、在途、未决等具体已知阻断原因。
         */
        private List<String> blockingReasons;
    }

    /**
     * 同一只读事务观察到的完整来源集合与实际owner。
     */
    @Data
    public static class SourceView {
        /**
         * 协议版本：MES_PHYSICAL_SOURCE_VIEW_V1。
         */
        private String version;
        /**
         * 实际租户ID文本。
         */
        private String tenantId;
        /**
         * 实际工厂。
         */
        private String factoryCode;
        /**
         * 实际认证用户ID文本。
         */
        private String actorUserId;
        /**
         * 实际认证账号。
         */
        private String actorCode;
        /**
         * 按精确库存ID排序的完整来源，不截断。
         */
        private List<SourceFact> sources;
    }

    /**
     * 统一当量校验结果；无产量或库存写。
     */
    @Data
    public static class Calculation {
        /**
         * 动作代码。
         */
        private String operationType;
        /**
         * 投入单位。
         */
        private String inputUnit;
        /**
         * 统一当量单位。
         */
        private String outputUnit;
        /**
         * 原始投入量合计，保持原单位。
         */
        private String inputQuantity;
        /**
         * 全部投入乘精确系数后的当量合计。
         */
        private String inputEquivalent;
        /**
         * GOOD输出当量合计。
         */
        private String goodQuantity;
        /**
         * 本次进入质量隔离的 NG 输出当量合计。没有 NG 的命令省略该字段，保留历史冻结原文。
         */
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private String ngQuantity;
        /**
         * SCRAP输出当量合计。
         */
        private String scrapQuantity;
        /**
         * 明确零量缺位数，文本交付。
         */
        private String missingPositionCount;
        /**
         * 每条真实源行在本次投入后的计算余量。
         */
        private Map<String, String> sourceRemainders;
        /**
         * 每条真实源行的投入当量。
         */
        private Map<String, String> sourceEquivalents;
        /**
         * 本次未选位置全集；实际执行必须由永久位置余额账验证。
         */
        private List<String> remainingPositions;

		/** 联产逐行折算和汇总使用的共同守恒单位，旧计算快照省略。 */
		@JsonInclude(JsonInclude.Include.NON_NULL)
		private String equivalentUnit;

		/** 联产逐实物行的数量及当量，旧计算快照省略。 */
		@JsonInclude(JsonInclude.Include.NON_NULL)
		private List<OutputMeasurement> outputs;
    }

	/** 联产预检行，仅陈述本次数学折算所采用的工程规格和数量。 */
	public record OutputMeasurement(
			/** 与申请及分配相同的输出键。 */ String outputKey,
			/** 对应工程规格键。 */ String outputSpecKey,
			/** 主产、联产、副产或余料角色。 */ String role,
			/** 产出物料编码。 */ String materialCode,
			/** 本行实物数量的计量单位。 */ String unit,
			/** 实物形态。 */ String objectType,
			/** 本行的合格、待判、报废或零量缺位。 */ String disposition,
			/** 原面板位置，拆分时为空字符串。 */ String positionCode,
			/** 本行实物量，精确十进制文本。 */ String quantity,
			/** 本行折合共同守恒单位的当量，精确十进制文本。 */ String equivalentQuantity) {
	}

    /**
     * 数学预检完整证据；明确无执行放行能力。
     */
    @Data
    public static class Preview {
        /**
         * MES_PHYSICAL_PREVIEW_V1 或采用逐规格计量的 MES_PHYSICAL_PREVIEW_V2。
         */
        private String version;
        /**
         * 本次实际范围和来源事实。
         */
        private SourceView sourceView;
        /**
         * 精确计量/分配核对结果。
         */
        private Calculation calculation;
        /**
         * 含实际owner、完整规范正文和来源事实的规范JSON。
         */
        private String previewSnapshot;
        /**
         * 按当前预检版本域计算的原正文 SHA-256。
         */
        private String fingerprint;
        /**
         * 当前第一段固定false，后续不得把预检SHA作为写许可。
         */
        private Boolean executionAvailable;
        /**
         * 数学校验与生产执行/冻结资格的明确边界。
         */
        private String message;
    }
}
