package com.kitex.mom.qms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;

import java.math.BigDecimal;
import java.util.List;

/** 核对末序原报工对应的全量检验、正式结果及 MES 放行。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface QmsTerminalQualityVerdictMapper {

	/** @return 原件目录缺失时为空，当前数据库账号权限不足时为 false。 */
	@Options(useCache = false)
	Boolean available();

	/**
	 * 批量查找当前工厂内已核对的原报工。调用方须将返回的检验阶段与工单冻结的应检配置比对。
	 *
	 * @param tenant 实际租户主键
	 * @param factory 实际工厂编码
	 * @param reportIds 当前工单范围内的原报工主键
	 * @return 每个不同原报工主键一条候选结论，缺证时保留原因
	 */
	List<Verdict> findOriginalVerdicts(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("reportIds") List<Long> reportIds);

	/** 正式合格仅在整笔原量已证明并应用时给出，其他情形由调用方保留待核。 */
	record Verdict(
			/** 原报工主键文本。 */ String reportId,
			/** QUALIFIED、PENDING 或 UNVERIFIED。 */ String state,
			/** 原报工单位。 */ String unit,
			/** 两端原件已证实的全量；其他状态为空。 */ BigDecimal quantity,
			/** 实际检验任务主键文本。 */ String inspectionTaskId,
			/** 正式 QMS 结果事件主键文本。 */ String inspectionEventId,
			/** 同一正式结果在 MES 应用的回执主键文本。 */ String mesApplicationId,
			/** 尚缺原件或当前结论不能使用的原因。 */ String issue,
			/** 原检验任务冻结的实际阶段，由调用方与工单应检阶段核对。 */ String inspectionStage) {
	}
}
