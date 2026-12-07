package com.kitex.mom.qms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.mom.qms.dto.QmsProductionQualityLossDTO.Direction;
import com.kitex.mom.qms.dto.QmsProductionQualityLossDTO.Kind;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** 只读 MES 和 QMS 正式原账，各分支显式按实际租户、工厂及精确关联取数。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface QmsProductionQualityLossMapper {

	/** @return 扩展的逐件历史原件尚未安装时为空，安装后返回本账号的实际查询权。 */
	@Select("""
			SELECT has_function_privilege(to_regprocedure('mom_qms.inspection_piece_loss_548(bigint,text,bigint)'), 'EXECUTE')
			""")
	@Options(useCache = false)
	Boolean pieceLossAvailable();

	/** @return 返工原件未安装时为空。只有两类取证均已安装且有权读取时为真。 */
	@Select("""
			WITH sources AS (
				SELECT to_regprocedure('mom_qms.inspection_rework_piece_loss_549(bigint,text,timestamp,timestamp)') AS piece,
					to_regprocedure('mom_qms.inspection_rework_batch_loss_549(bigint,text,timestamp,timestamp)') AS batch
			)
			SELECT CASE WHEN piece IS NULL AND batch IS NULL THEN NULL
				ELSE coalesce(has_function_privilege(piece, 'EXECUTE') AND has_function_privilege(batch, 'EXECUTE'), false) END
			FROM sources
			""")
	@Options(useCache = false)
	Boolean reworkLossAvailable();

	/** 同一快照读取有界全量，调用方在计算汇总后才分页。旧库和权限不足由业务入口提示。 */
	List<Fact> facts(
			@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("fromAt") LocalDateTime fromAt, @Param("toAt") LocalDateTime toAt,
			@Param("orderCode") String orderCode, @Param("operationCode") String operationCode,
			@Param("shiftCode") String shiftCode, @Param("kind") String kind, @Param("reasonCode") String reasonCode,
			@Param("unit") String unit, @Param("unclassified") boolean unclassified, @Param("pieceLoss") boolean pieceLoss,
			@Param("reworkLoss") boolean reworkLoss,
			@Param("limit") int limit);

	/** 已关联的原业务动作，数量可空仅用于暴露原件核验缺口。 */
	record Fact(
			/** MES 或 QMS 来源类别。 */ String source,
			/** 正向来源主键。 */ String originalId,
			/** 本动作主键。 */ String eventId,
			/** 四类生产质量事实之一。 */ Kind kind,
			/** 正向发生或正式逆向。 */ Direction direction,
			/** 本地业务事件发生时刻。 */ LocalDateTime happenedAt,
			/** 原工单编码。 */ String orderCode,
			/** 原工序任务编码。 */ String operationCode,
			/** 已唯一关联的原派工班次。 */ String shiftCode,
			/** 物料原码。 */ String materialCode,
			/** 原量单位。 */ String unit,
			/** 正向或逆向的正数原量，待核为空。 */ BigDecimal quantity,
			/** 冻结原因编码。 */ String reasonCode,
			/** 冻结原因名称。 */ String reasonLabel,
			/** 原质检任务主键。 */ String inspectionTaskId,
			/** 同厂不合格品单主键。 */ String ncrId,
			/** 原业务申请或回执编号。 */ String refNo,
			/** 原量当前不可认定的具体原因。 */ String issue,
			/** 同一工序判定与原报工、原实物份额的凭证 JSON。 */ String evidence) {
	}
}
