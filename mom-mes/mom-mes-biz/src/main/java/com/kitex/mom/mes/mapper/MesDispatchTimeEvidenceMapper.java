package com.kitex.mom.mes.mapper;

import com.kitex.mom.mes.dto.MesProductionTimeDTO.Fact;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** 在工时对照的同一读事务内，按实际组织和原派工读取标准比较所需的原始事实。 */
@Mapper
public interface MesDispatchTimeEvidenceMapper {

	/** 确认当前数据库角色可读 §515 准备凭证并调用其有效段核验函数。 */
	boolean setupLedgerInstalled();

	/**
	 * 读取原派工所有准备段，包含打开、取消和缺少结束凭证的段。返回第 20,001 条用于判定超限。
	 * 调用前须确认准备账已安装，才可核验正式准备时长。
	 */
	List<Setup> setups(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("arrangeId") Long arrangeId);

	/** 确认原报工存档使用的工单、工序、派工编码在指定组织均能唯一定位。 */
	boolean outputSourceUnique(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("arrangeId") Long arrangeId);

	/**
	 * 读取唯一原派工的主报工及纠正后余额，保留不明余额和退回重过站标记。
	 * 以第 20,001 条识别超限，须结合来源唯一性才能将空列表解释为无报工。
	 */
	List<Output> outputs(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("arrangeId") Long arrangeId);

	/**
	 * 按原派工主键读取完整 RUN 段。冗余业务编码或时长不一致的记录也返回，标记为不可用于效率核算。
	 */
	List<Fact> processingRuns(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("arrangeId") Long arrangeId);

	/**
	 * 读取整张派工的原暂停。真实端点取暂停闭合 RUN 和复工开启 RUN，数据库观察时刻只用于检查原事件顺序。
	 * 缺源保留为不可用事实，返回第 20,001 条用于判定超限。
	 */
	List<Fact> processingPauses(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("arrangeId") Long arrangeId);

	/** 判断原派工是否仍有待审核申报或待审核作废的人工工时。 */
	boolean pendingLabor(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("arrangeId") Long arrangeId);

	/**
	 * @param id 原准备段主键
	 * @param startTime 现场开始准备时刻
	 * @param endTime 现场结束或取消时刻，打开段为空
	 * @param state 原准备段状态，包括 OPEN、CLOSED、CANCELLED
	 * @param eligible 是否完整核对同一原准备段的实际开始和正常结束凭证
	 * @param verifiedCancellation 是否完整核对同一原准备段的实际开始和正式取消凭证
	 */
	record Setup(String id, LocalDateTime startTime, LocalDateTime endTime, String state, boolean eligible,
			boolean verifiedCancellation) {
	}

	/**
	 * @param id 主报工原件主键
	 * @param reportTime 原次报工时刻，用于对照所选统计期间
	 * @param material 原报工物料编码
	 * @param unit 报工数量单位
	 * @param kind 正常报工、退回重过站或无法核实的原件业务种类
	 * @param effectiveQuantity 当前有效量，使用原报工单位，数量无法核平时为空
	 */
	record Output(String id, LocalDateTime reportTime, String material, String unit, String kind,
			BigDecimal effectiveQuantity) {
	}
}
