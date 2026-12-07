package com.kitex.mom.mdm.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.util.List;

/** 读取 MES 已提交的实际返工派工、已领实物和冻结用量，动态表过滤由源函数实现。 */
@Mapper
public interface MdmReworkToolingAuthorityMapper {

    /**
     * @param arrangeCode 权威派工编码，用于业务原号与实际派工的核对
     * @param operationId 原实际工序主键，工序固定记账的身份
     * @param toolingCode 当前轮次对应的工装实物码
     * @param usage 固定原账用量或当前轮次实际用量，寿命单位以该工装为准
     * @param chargingMode FIXED 固定次数，VARIABLE 按实际数量或闭合工时计算
     * @param fixedRequestId 固定用量已登记的真实原账，变动行为空
     * @param fixedBusinessCode 固定原账承担派工，变动行为空
     */
    record AuthorityLine(String arrangeCode, Long operationId, String toolingCode, BigDecimal usage,
            String chargingMode, String fixedRequestId, String fixedBusinessCode) {
    }

    /** report 为空时读取当前轮次的固定原账；完工时必须用已实际提交的逐件报工主键。 */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Options(useCache = false)
    @Select("""
            SELECT arrange_code, operation_id, tooling_code, usage, charging_mode, fixed_request_id, fixed_business_code
            FROM mom_mes.piece_rework_tooling_authority_466(
                #{tenant}, #{factory}, #{arrange}, #{version}, #{report,jdbcType=BIGINT})
            ORDER BY tooling_code
            """)
    List<AuthorityLine> facts(@Param("tenant") long tenant, @Param("factory") String factory,
            @Param("arrange") long arrange, @Param("version") int version, @Param("report") Long report);
}
