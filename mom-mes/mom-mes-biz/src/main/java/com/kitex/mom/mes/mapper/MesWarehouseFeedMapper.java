package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.kitex.common.data.datascope.MomBaseMapper;
import com.kitex.mom.mes.dto.MesWarehouseFeedLeftDTO;
import com.kitex.mom.mes.dto.MesWarehouseFeedUsageDTO;
import com.kitex.mom.mes.entity.MesWarehouseFeedEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/** 按实际租户和工厂核对已投未耗数量。 */
@Mapper
public interface MesWarehouseFeedMapper extends MomBaseMapper<MesWarehouseFeedEntity> {

	/** 当前组织按真实投料行分页；关键词匹配任一单号、物料编码、名称或批次。 */
	IPage<MesWarehouseFeedUsageDTO> usagePage(Page<MesWarehouseFeedUsageDTO> page, @Param("tenant") Long tenant,
			@Param("factory") String factory, @Param("keyword") String keyword, @Param("usageState") String usageState);

	/** 工站按所选工单、派工和工序任务精确查询，数量异常的分组返回空余额。 */
	List<MesWarehouseFeedLeftDTO> queryTaskFeedList(@Param("query") MesWarehouseFeedLeftDTO query,
			@Param("tenant") Long tenant);

	/** 管理端按业务条件分页，保留有余额或数量待核的分组。 */
	IPage<MesWarehouseFeedLeftDTO> queryLeftPage(Page<MesWarehouseFeedLeftDTO> pageParam,
			@Param("query") MesWarehouseFeedLeftDTO query, @Param("tenant") Long tenant);
}
