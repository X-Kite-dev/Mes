package com.kitex.mom.qms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.math.BigDecimal;
import java.util.List;

/** 只读核对末序原件的实际报废、MRB 放行及逐件返工，查询显式限定原工单及组织。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface QmsTerminalQualityDispositionMapper {

	/**
	 * 核已安装的只读取证目录及本账号权限。缺少依据时调用方保留待核。
	 *
	 * @return 已具备本查询全部取证依赖
	 */
	boolean available();

	/** @return 是否可读取 MRB 放行与让步新增依赖的原件及审计账。 */
	boolean exceptionAvailable();

	/**
	 * 对已核身份的报工批量查询。无相关业务动作的原件不返回行。
	 *
	 * @param tenant 当前实际授权租户
	 * @param factory 当前实际授权工厂
	 * @param orderId 原生产工单主键
	 * @param operationId 冻结唯一末序的工序任务主键
	 * @param unit 原报工计量单位
	 * @param reportIds 当前结果查得的正常报工主键
	 * @param ngIds 当前结果查得的直报不良主键，不能与正常报工主键混用
	 * @param includeMrbAcceptance 已核可读取 MRB 放行及让步的附加原件和审计账
	 * @return 已核终局、已确认在途状态或不能认定的原因
	 */
	List<Disposition> findDispositions(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("orderId") Long orderId, @Param("operationId") Long operationId, @Param("unit") String unit,
			@Param("reportIds") List<Long> reportIds, @Param("ngIds") List<Long> ngIds,
			@Param("includeMrbAcceptance") boolean includeMrbAcceptance);

	/** 按原报工身份返回一条互斥结果。仅全原份额获证时回传终局数量。 */
	record Disposition(
			/** REPORT 正常报工或 NG 直报不良。 */ String sourceKind,
			/** 原报工或原直报不良主键。 */ String reportId,
			/** 终局或待定状态，由实际物理和正式质量回执给出。 */ String state,
			/** 已核终局份额，按原报工单位，待定或待核为空。 */ BigDecimal quantity,
			/** 同轮原 QMS RESULT 主键，缺证为空。 */ String qualityEventId,
			/** 当前或待核返工报工主键。 */ String reworkReportId,
			/** 与实际返工报工同步的原完工世代。 */ String completionVersion,
			/** 实际报废或 MRB 例外接收的原执行回执。 */ String dispositionReceiptId,
			/** 同案独立异岗核验回执。 */ String verificationReceiptId,
			/** 处置、复检或待核的业务原因。 */ String reason) {
	}
}
