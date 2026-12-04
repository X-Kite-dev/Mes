package com.kitex.mom.mes.dto;

import com.kitex.mom.mes.entity.MesToolingExecutionEntity;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/** 工站扫码领用原派工冻结工装。 */
@Data
public class MesToolingCheckInDTO {
	/** 实际租户和工厂内的原派工主键。 */
	@Schema(description = "派工主键")
	private Long arrangeId;

	/** 本次现场实扫的完整工装编码集合。 */
	@Schema(description = "完整实扫工装编码")
	private List<String> toolingCodes = new ArrayList<>();

	/** 从同派工工装视图读得的执行轮次，旧客户端省略时按 0 校验。 */
	@Schema(description = "实际完工轮次，从 0 开始")
	private Integer completionVersion;

	/**
	 * 同组织派工工装状态，实物明细包含各轮原领还与结算记录。
	 * @param completionVersion 当前可办理的实际完工轮次，从 0 开始
	 * @param tenantId 当前实际租户，雪花主键按文本交付
	 * @param factoryCode 当前实际工厂编码
	 * @param arrangeId 原派工主键，按文本交付
	 * @param arrangeCode 原派工编码
	 * @param arrangeStatus 当前派工状态
	 * @param checkInAvailable 当前账号和派工状态允许扫码领用
	 * @param rows 本派工的各轮工装流水，未领用时为空列表
	 */
	public record ExecutionScope(Integer completionVersion, String tenantId, String factoryCode, String arrangeId,
			String arrangeCode, String arrangeStatus, boolean checkInAvailable, List<MesToolingExecutionEntity> rows) {
	}
}
