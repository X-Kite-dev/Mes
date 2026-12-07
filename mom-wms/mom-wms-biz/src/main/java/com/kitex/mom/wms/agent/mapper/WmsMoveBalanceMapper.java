package com.kitex.mom.wms.agent.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.mom.wms.agent.model.WmsMoveBalance.Move;
import com.kitex.mom.wms.agent.model.WmsMoveBalance.Stock;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

/** 按仓库和精确库存主键读取移库原账，包括已耗尽的归档库存。 */
@Mapper
public interface WmsMoveBalanceMapper {

    String IDS = "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>";

    String MOVE_COLUMNS = "id, bill_no, source_stock_id AS source_id, target_stock_id AS target_id,"
            + " old_site_code AS old_site, new_site_code AS new_site, mat_code AS material, mat_batch AS batch,"
            + " mat_unit AS unit, mat_num::numeric AS qty, create_time AS moved_at,"
            + " CASE WHEN mat_num::text NOT IN ('NaN', 'Infinity', '-Infinity')"
            + " THEN mat_num::text::numeric END AS document_qty";

    /**
     * 保留取证时间缺失的旧明细。余量计算沿用库存快照的数量口径，单据数量使用第 478 节同一十进制文本口径。
     */
    @Select("<script>SELECT " + MOVE_COLUMNS + " FROM mom_wms.wms_material_move_site"
            + " WHERE tenant_id=#{tenant} AND factory_code=#{factory} AND warehouse_code=#{warehouse}"
            + " AND del_flag='0' AND source_stock_id IN " + IDS
            + " AND (create_time &gt;= #{since} OR create_time IS NULL) ORDER BY create_time NULLS FIRST, id"
            + " LIMIT #{limit}</script>")
    List<Move> moves(@Param("tenant") Long tenant, @Param("factory") String factory,
                     @Param("warehouse") String warehouse, @Param("ids") Collection<Long> ids,
                     @Param("since") LocalDateTime since, @Param("limit") int limit);

    /** 旧库或 WMS 运行角色缺少读取函数授权时，跳过复位回执查询以保留普通移库对账。 */
    @Select("""
            SELECT pg_catalog.to_regclass('mom_wms.wms_site_move_reversal_478') IS NOT NULL
                AND COALESCE(pg_catalog.has_function_privilege(
                    pg_catalog.to_regprocedure('mom_wms.read_site_move_reversal_478(bigint,text,text,text,bigint)'),
                    'EXECUTE'), false)
            """)
    boolean canReadReversals();

    /**
     * 按已追踪的原移库或反向移库明细读取本仓正式复位回执。
     * 仅调用带显式租户、工厂及仓库边界的读取函数，应用账号无需直接访问私有回执账。
     */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("""
            <script>
            SELECT DISTINCT reversal.proof::text
            FROM (VALUES
                <foreach collection="ids" item="id" separator=",">(#{id}::bigint)</foreach>
            ) AS seed(move_id)
            CROSS JOIN LATERAL mom_wms.read_site_move_reversal_478(
                #{tenant}, #{factory}, #{warehouse}, NULL::text, seed.move_id
            ) AS reversal(proof)
            WHERE reversal.proof IS NOT NULL
            </script>
            """)
    List<String> reversalReceipts(@Param("tenant") Long tenant, @Param("factory") String factory,
                                  @Param("warehouse") String warehouse, @Param("ids") Collection<Long> ids);

    /** 核对原移库与反向移库的正式明细，允许查回调查取证前的原单。 */
    @Select("<script>SELECT " + MOVE_COLUMNS + " FROM mom_wms.wms_material_move_site"
            + " WHERE tenant_id=#{tenant} AND factory_code=#{factory} AND warehouse_code=#{warehouse}"
            + " AND del_flag='0' AND id IN " + IDS + "</script>")
    List<Move> movesById(@Param("tenant") Long tenant, @Param("factory") String factory,
                         @Param("warehouse") String warehouse, @Param("ids") Collection<Long> ids);

    /** 当前 WMS 每一移入切片新建目标库存行。多来源旧账不可把该目标的全部实存归给本调查。 */
    @Select("<script>SELECT target_stock_id FROM mom_wms.wms_material_move_site"
            + " WHERE tenant_id=#{tenant} AND factory_code=#{factory} AND warehouse_code=#{warehouse}"
            + " AND del_flag='0' AND target_stock_id IN " + IDS
            + " GROUP BY target_stock_id HAVING COUNT(*) &gt; 1</script>")
    List<Long> sharedTargets(@Param("tenant") Long tenant, @Param("factory") String factory,
                             @Param("warehouse") String warehouse, @Param("ids") Collection<Long> ids);

    /** 显式读取删除标志，区分归档和查无此行。 */
    @Select("<script>SELECT id, site_code AS site, mat_code AS material, mat_batch AS batch, mat_unit AS unit,"
            + " mat_num::numeric AS qty, del_flag::text AS deleted FROM mom_wms.wms_live_stock"
            + " WHERE tenant_id=#{tenant} AND factory_code=#{factory} AND warehouse_code=#{warehouse}"
            + " AND id IN " + IDS + "</script>")
    List<Stock> stocks(@Param("tenant") Long tenant, @Param("factory") String factory,
                       @Param("warehouse") String warehouse, @Param("ids") Collection<Long> ids);
}
