package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.kitex.mom.mes.dto.MesDispatchWorkbenchDTO;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 生产派工
 *
 * @author kitex
 * @since 2025-05-06
 */
@Mapper
public interface MesTaskArrangeMapper extends BaseMapper<MesTaskArrangeEntity> {

    /** 同工厂、班次及工位的接收/开工互斥至事务结束。不同工单也须先锁再读占用。 */
    @Select("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(#{key}, 0))")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    int lockStationOccupancy(@Param("key") String key);

    /**
     * 返回同一执行人、班次在该工位的冲突派工号。接收还核暂停任务。
     * 实际站已确定时只匹配实际站。旧行缺实际站才按其原候选列表判断。
     * @param limit 写入只取一条，开工准备可取多条作为占用依据
     */
    @Select("""
            SELECT a.code
            FROM mom_mes.mes_task_arrange a
            WHERE a.tenant_id = #{tenant} AND a.factory_code = #{factory} AND a.del_flag = '0'
              AND a.id != #{arrangeId} AND a.shift_code = #{shift}
              AND #{worker} = ANY(string_to_array(a.worker_code, ','))
              AND (a.actual_worksite_code = #{site}
                   OR (NULLIF(a.actual_worksite_code, '') IS NULL
                       AND #{site} = ANY(string_to_array(a.worksite_codes, ','))))
              AND (a.status IN ('RECEIVE', 'PRODUCT') OR (#{receiving} AND a.status = 'PAUSE'))
            ORDER BY a.id
            LIMIT #{limit}
            """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<String> stationConflicts(@Param("tenant") Long tenant, @Param("factory") String factory,
                                  @Param("shift") String shift, @Param("site") String site,
                                  @Param("worker") String worker, @Param("arrangeId") Long arrangeId,
                                  @Param("receiving") boolean receiving, @Param("limit") int limit);

    /**
     * 只聚合当前分页工单的真实工序任务，避免跨组织计数及逐单查询。
     */
    @Select({"<script>",
            "SELECT task_code AS \"taskCode\", count(*) AS \"processTaskCount\"",
            "FROM mom_mes.mes_produce_task",
            "WHERE tenant_id = #{tenantId} AND factory_code = #{factoryCode} AND del_flag = '0'",
            "AND task_code IN <foreach collection='taskCodes' item='code' open='(' separator=',' close=')'>#{code}</foreach>",
            "GROUP BY task_code",
            "</script>"})
    List<MesDispatchWorkbenchDTO.ProcessCount> countProcessTasks(@Param("tenantId") Long tenantId,
                                                                 @Param("factoryCode") String factoryCode,
                                                                 @Param("taskCodes") List<String> taskCodes);

    /**
     * 历史派工与活动派工分别计数；关闭/完工的派工不冒充当前可执行资源。
     */
    @Select({"<script>",
            "SELECT task_code AS \"taskCode\", count(*) AS \"dispatchCount\",",
            "count(*) FILTER (WHERE status NOT IN ('CLOSE', 'FINISH')) AS \"activeDispatchCount\",",
            "count(DISTINCT produce_task_code) FILTER (WHERE status NOT IN ('CLOSE', 'FINISH')) AS \"activeProcessCount\",",
            "max(dispatcher_time) AS \"latestDispatchTime\"",
            "FROM mom_mes.mes_task_arrange",
            "WHERE tenant_id = #{tenantId} AND factory_code = #{factoryCode} AND del_flag = '0'",
            "AND task_code IN <foreach collection='taskCodes' item='code' open='(' separator=',' close=')'>#{code}</foreach>",
            "GROUP BY task_code",
            "</script>"})
    List<MesDispatchWorkbenchDTO.DispatchSummary> summarizeDispatches(@Param("tenantId") Long tenantId,
                                                                      @Param("factoryCode") String factoryCode,
                                                                      @Param("taskCodes") List<String> taskCodes);
}
