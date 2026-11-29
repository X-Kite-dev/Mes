package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.kitex.mom.mes.entity.MesTaskReportUnqualifiedEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;

/**
 * 生产报工-不合格品上报
 *
 * @author kitex
 * @since 2025-05-06
 */
@Mapper
public interface MesTaskReportUnqualifiedMapper extends BaseMapper<MesTaskReportUnqualifiedEntity> {

	/**
	 * 汇总同一实际工序下各班次、派工已登记的直接不良量，单位为工单产品基本单位。
	 * 无记录返回零，历史行数量缺失或非正返回空，调用方须阻止继续占用。
	 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT CASE WHEN count(*) = count(unqualified_num)
			                 AND coalesce(min(unqualified_num), 1) > 0
			            THEN coalesce(sum(unqualified_num), 0) END
			FROM "mom_mes".mes_task_report_unqualified
			WHERE tenant_id = #{tenantId} AND factory_code = #{factory}
			  AND task_code = #{task} AND produce_task_code = #{process} AND del_flag = '0'
			""")
	BigDecimal reportedAtNode(@Param("tenantId") Long tenantId, @Param("factory") String factory,
			@Param("task") String task, @Param("process") String process);

    /**
     * 新原计量写前检查实际数据库保护，不以本地配置或缓存代表就绪。
     */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("SELECT \"mom_mes\".mom_production_ng_source_ready() AND \"mom_mes\".mom_production_ng_identification_ready_v1()")
    Boolean sourceReady();
}
