package com.kitex.mom.qms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.mom.qms.mapper.QmsTerminalQualityVerdictMapper.Verdict;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/** 核对末序普通逐件报工是否在冻结的每个检验阶段完成同件全检及正式放行。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface QmsTerminalQualitySerialMapper {

	/** @return 目录、既有证据函数与当前数据库账号读取权限均就绪时返回 true。 */
	@Options(useCache = false)
	Boolean available();

	/**
	 * 查同一原报工在所有适用阶段的最新正式原件，整件放行后回传实际承担放行的应用回执。
	 *
	 * @param tenant 经授权的原工单租户主键
	 * @param factory 经授权的原工单工厂编码
	 * @param reportIds 当前末序范围内已核对的逐件原报工主键
	 * @return 每笔已查原报工一条状态；缺任一阶段或后续处置未闭合时保留原因
	 */
	List<Verdict> findOriginalSerialVerdicts(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("reportIds") List<Long> reportIds);
}
