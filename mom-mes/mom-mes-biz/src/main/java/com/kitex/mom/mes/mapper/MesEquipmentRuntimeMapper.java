package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.mom.mes.dto.MesProductionTimeDTO.Query;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** 从已授权当前组织读取派工与已留存设备观察，查询函数保留精确秒数。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface MesEquipmentRuntimeMapper {

	/** 原工时范围内的完整有界取证。单段回查时才返回该段的原采集集合。 */
	@Select("""
			SELECT * FROM mom_mes.equipment_runtime_559(
				#{tenant},#{factory},#{q.startTime},#{q.endTime},#{observed},#{q.taskCode},#{q.produceTaskCode},
				#{q.arrangeCode},CAST(#{q.arrangeId} AS bigint),#{q.workshopCode},#{q.shiftCode},#{segment})
			""")
	List<Fact> facts(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("q") Query scope,
			@Param("observed") LocalDateTime observed, @Param("segment") Long detailSegment);

	/** 指标前的原生产段及裁切后、已验完整的物理运行与停机时间。 */
	record Fact(
			/** 原连续生产段主键。 */ String segmentId,
			/** 原派工主键。 */ String arrangeId,
			/** 原工单编码。 */ String taskCode,
			/** 原工序任务编码。 */ String operationCode,
			/** 原派工编码。 */ String arrangeCode,
			/** 原设备编码，可空。 */ String deviceCode,
			/** 有据的裁切开始，可空。 */ LocalDateTime windowFrom,
			/** 有据的裁切结束，可空。 */ LocalDateTime windowTo,
			/** 完整设备运行秒，可空。 */ BigDecimal runSeconds,
			/** 完整设备停机秒，可空。 */ BigDecimal stopSeconds,
			/** 待核代码，可空。 */ String reason,
			/** 裁切窗口内独立的原采集条数。 */ Long observationCount,
			/** 按实际采集记录返回下钻证据，可空。 */ String sourceJson) {
	}
}
