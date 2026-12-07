package com.kitex.mom.mes.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/** 工序任务页面从原单进入时使用的精确定位条件。 */
@Data
public class MesProduceTaskLocationQuery {

	/** 旧链接的完整工序任务编号。可以用原主键或原工单进一步核定。 */
	@Schema(description = "精确工序任务编号")
	private String exactProduceTaskCode;

	/** 完整生产工单编号，用于查找原工单及有效工序任务。 */
	@Schema(description = "精确生产工单编号")
	private String exactTaskCode;

	/** 工序任务原主键文本，保持雪花 ID 精度。 */
	@Schema(description = "精确工序任务主键")
	private String linkedProduceTaskId;

	/** 生产工单原主键文本，保持雪花 ID 精度。 */
	@Schema(description = "精确生产工单主键")
	private String linkedTaskId;

	/** 原链接的租户 ID 文本。提供时须与实际授权租户相同。 */
	@Schema(description = "原单租户")
	private String sourceTenant;

	/** 原链接的工厂编码。提供时须与实际授权工厂相同。 */
	@Schema(description = "原单工厂")
	private String sourceFactory;

	/** 含空值的定位参数仍视为定位请求，由服务端拒绝无效原单参数。 */
	public boolean requested() {
		return exactProduceTaskCode != null || exactTaskCode != null
				|| linkedProduceTaskId != null || linkedTaskId != null || sourceTenant != null || sourceFactory != null;
	}
}
