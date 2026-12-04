package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.kitex.mom.mes.entity.MesShiftHandover;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface MesShiftHandoverMapper extends BaseMapper<MesShiftHandover> {
    @Select("SELECT pg_advisory_xact_lock(hashtextextended(#{key},0))")
    void lockKey(@Param("key") String key);

    /** 兼容尚未装入正式交接元数据的部署。 */
    @Select("""
            SELECT count(*) = 2
            FROM pg_catalog.pg_attribute
            WHERE attrelid = pg_catalog.to_regclass('mom_mes.mes_shift_handover')
              AND attname IN ('formal_snapshot_json', 'formal_fingerprint') AND attnum > 0 AND NOT attisdropped
            """)
    boolean formalShiftWindowReady();

    /**
     * 取实际接收的班次窗口，摘要校验后只投影班次信息，避免把人员和现场声明带入统计。
     * 摘要不符时仍保留原边界供服务标注待核。
     */
    @Select("""
            SELECT h.id, h.window_start, h.window_end,
                   CASE WHEN h.formal_fingerprint = encode(sha256(convert_to(h.formal_snapshot_json, 'UTF8')), 'hex')
                        THEN jsonb_build_object(
                            'contract', h.formal_snapshot_json::jsonb -> 'contract',
                            'tenantId', h.formal_snapshot_json::jsonb -> 'tenantId',
                            'factoryCode', h.formal_snapshot_json::jsonb -> 'factoryCode',
                            'sourceShift', h.formal_snapshot_json::jsonb -> 'sourceShift'
                        )::text END AS evidence
            FROM mom_mes.mes_shift_handover h
            WHERE h.tenant_id = #{tenant} AND h.factory_code = #{factory} AND h.del_flag = '0'
              AND h.status = 'ACCEPTED' AND h.formal_snapshot_json IS NOT NULL
              AND h.window_start < #{end} AND h.window_end > #{start}
            ORDER BY h.window_start, h.id
            LIMIT #{limit}
            """)
    @ConstructorArgs({
            @Arg(column = "id", javaType = Long.class),
            @Arg(column = "window_start", javaType = LocalDateTime.class),
            @Arg(column = "window_end", javaType = LocalDateTime.class),
            @Arg(column = "evidence", javaType = String.class)
    })
    List<FormalShiftWindow> acceptedShiftWindows(@Param("tenant") long tenant, @Param("factory") String factory,
                                                 @Param("start") LocalDateTime start, @Param("end") LocalDateTime end,
                                                 @Param("limit") int limit);

    /**
     * 已实际接班的原凭证最小读取投影。
     * @param id 原交接单主键
     * @param windowStart 原交接起点
     * @param windowEnd 原交接终点
     * @param evidence 已核摘要的班次及组织 JSON，摘要不符时为空
     */
    record FormalShiftWindow(Long id, LocalDateTime windowStart, LocalDateTime windowEnd, String evidence) {
    }
}
