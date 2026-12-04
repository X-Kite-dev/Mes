package com.kitex.mom.mdm.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** MES 在实际派工完工时提交的工序固定用量与本班变动用量。 */
@Data
public class MdmSplitToolingUsageDTO {

	/** 当前组织内实际 MES 工序任务主键，所有班次共用固定扣减原号。 */
	@Schema(description = "实际 MES 工序任务主键")
	private Long operationId;

	/** 本次完成加工的真实派工编码。 */
	@Schema(description = "完工派工编码")
	private String arrangeCode;

	/** 本派工按产量或工时分配到的正用量，以各工装台账寿命单位计量。 */
	@Schema(description = "本派工变动用量")
	private Map<String, BigDecimal> variableUsage;

	/** 工序冻结的固定实物与整道工序的一次用量，以各工装台账寿命单位计量。 */
	@Schema(description = "整道工序固定用量")
	private Map<String, BigDecimal> fixedUsage;

	/** 旧结算方式下可能已承担固定扣账的原派工编码，由 MES 按实际工序核定。 */
	@Schema(description = "需核对旧扣减流水的原派工")
	private List<String> priorHolders;

	/** 原 MES 归还记录已登记正固定实扣时，MDM 必须找回该派工旧流水。 */
	@Schema(description = "已登记旧固定实扣的派工")
	private String recordedLegacyPayer;

	/** 已完工旧派工只核回原变动流水，禁止补造历史变动扣账。 */
	@Schema(description = "核回升级前已完工派工")
	private boolean recoverReleased;

	/** MDM 同一事务确认的两组实际流水，固定部分始终返回首笔真实扣减凭证。 */
	public record Receipt(
			@Schema(description = "本次申请结算的实际派工") String arrangeCode,
			@Schema(description = "固定用量的实际扣减派工") String fixedArrangeCode,
			@Schema(description = "固定用量的 MDM 原请求号") String fixedRequestId,
			@Schema(description = "固定原单的实物与实际扣减量") Map<String, BigDecimal> fixedUsage,
			@Schema(description = "本派工的正变动用量回执") List<MdmToolingUsageResultDTO> variableReceipts) {
	}
}
