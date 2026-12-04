package com.kitex.mom.mes.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

import java.util.List;

/**
 * 实物转换正式执行命令与永久回执。
 * 执行正文只引用既有命令、来源占用和已确认位置原账，不接受客户端重传库存、工程或计算结果。
 */
public final class MesPhysicalTransformExecutionDTO {

    private MesPhysicalTransformExecutionDTO() {
    }

    /**
     * 当前数据库正式 NG 和联产过账能力。终端启用后，执行仍在实际工厂锁内重核。
	 * @param ngOutputAvailable 旧转换 NG 隔离及建案能力
	 * @param jointOutput 按正式工程规格联产拆分的库存、流水和质量守卫是否就绪
	 * @param jointDepanel 联产拆板的板位采集、异岗确认、位置消费及逐物料过账守卫是否就绪
	 * @param releasedSourceTransform 是否可用正式放行子库存办理再次转换
     */
    public record Capabilities(boolean ngOutputAvailable, boolean jointOutput, boolean jointDepanel,
            boolean releasedSourceTransform) {
    }

    /**
     * 正式执行确认；全部身份均按文本传输，服务端只做期望值比对。
     */
    @Data
    public static class Apply {
        /**
         * 固定MES_PHYSICAL_TRANSFORM_APPLY_V1。
         */
        private String version;
        /**
         * 页面观察租户，只与当前实际租户比对。
         */
        private String expectedTenantId;
        /**
         * 页面观察工厂，只与当前factory-code比对。
         */
        private String expectedFactoryCode;
        /**
         * 页面观察本人，只与当前认证用户比对。
         */
        private String expectedActorUserId;
        /**
         * 原永久命令全文SHA。
         */
        private String expectedCommandFingerprint;
        /**
         * 原服务器来源占用全文SHA。
         */
        private String expectedHoldFingerprint;
        /**
         * DEPANEL必须提供已确认位置原账ID；其他动作必须为空串。
         */
        private String positionSurveyId;
        /**
         * DEPANEL必须提供原位置采集全文SHA；其他动作必须为空串。
         */
        private String positionSurveyFingerprint;
        /**
         * 本次不可变执行确认说明。
         */
        private String reason;
    }

    /**
     * 精确投入库存及实际扣减证据。
     */
    @Data
    public static class InputLine {
        private String inputId;
        private String stockId;
        private String sourceReportId;
        /** 放行投入直接所属的原质量案。普通报工投入省略。 */
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private String qualityOriginCaseId;
        /** 放行投入的独立处置回执。普通报工投入省略。 */
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private String qualityReleaseReceiptId;
        /** 本放行子库存的实际出生流水。普通报工投入省略。 */
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private String sourceBirthFlowId;
        private String materialCode;
        private String unit;
        private String quantity;
        private String beforeQuantity;
        private String afterQuantity;
        private String outFlowId;
        private String sourceFingerprint;
    }

    /**
     * 每个输出的实际结果；报废和缺位不伪造可用库存。
     */
    @Data
    public static class OutputLine {
        private String outputId;
        private String outputKey;
        private String identifier;
        private String objectType;
        private String disposition;
        private String positionCode;
        private String quantity;
        private String resultStockId;
        private String inFlowId;
        /**
         * NG 输出真实初始隔离案主键，其他输出不适用。处置后仍按原执行回执返回同一编号。
         */
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private String qualityCaseId;

		/** 原联产工程输出规格键，旧单省略。 */
		@JsonInclude(JsonInclude.Include.NON_NULL)
		private String outputSpecKey;

		/** 原联产规格物料编码，旧单省略。 */
		@JsonInclude(JsonInclude.Include.NON_NULL)
		private String materialCode;

		/** 本行实物数量的原生单位，旧单沿用统一输出单位。 */
		@JsonInclude(JsonInclude.Include.NON_NULL)
		private String unit;

		/** 按回执共同单位记录的本行守恒当量，旧单省略。 */
		@JsonInclude(JsonInclude.Include.NON_NULL)
		private String equivalentQuantity;
    }

    /**
     * 原投入至输出的不可变当量边。
     */
    @Data
    public static class AllocationLine {
        private String allocationId;
        private String stockId;
        private String outputKey;
        private String quantity;
    }

    /**
     * 永久执行回执；ABSENT不证明请求未到达，必须保留原号核账。
     */
    @Data
    public static class Receipt {
        private String requestId;
        private String executionId;
        private String executionVersion;
        private String commandId;
        private String commandFingerprint;
        private String holdId;
        private String holdFingerprint;
        private String tenantId;
        private String factoryCode;
        private String actorUserId;
        private String actorCode;
        /**
         * APPLIED/ABSENT/UNAVAILABLE。
         */
        private String status;
        private String operationType;
        private String materialCode;
        private String inputUnit;
        private String outputUnit;

		/** 联产的共同守恒单位，用于各状态合计及源分配；不是逐行实物单位。旧单省略。 */
		@JsonInclude(JsonInclude.Include.NON_NULL)
		private String equivalentUnit;
        private String inputQuantity;
        private String goodQuantity;
        /**
         * 本执行初始建立的 NG 隔离量，使用本单输出单位。原执行无 NG 时省略。
         */
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private String ngQuantity;
        private String scrapQuantity;
        private String positionSurveyId;
        /** 再次转换所用的目标派工主键。由原命令固定，普通转换省略。 */
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private String targetArrangeId;
        private String applySnapshot;
        private String applyFingerprint;
        private String calculationSnapshot;
        private String calculationFingerprint;
        private String receiptSnapshot;
        private String receiptFingerprint;
        private String appliedTime;
        private List<InputLine> inputs;
        private List<OutputLine> outputs;
        private List<AllocationLine> allocations;
        private String message;
    }
}
