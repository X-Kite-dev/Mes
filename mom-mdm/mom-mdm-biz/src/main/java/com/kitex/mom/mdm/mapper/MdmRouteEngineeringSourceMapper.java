package com.kitex.mom.mdm.mapper;

import com.kitex.mom.mdm.dto.MdmProcedureLaborQuotaDTO;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 工程发布的限定来源，按实际组织读取完整模具绑定和工序定额。
 */
@Mapper
public interface MdmRouteEngineeringSourceMapper {

    /**
     * 返回该真实路线全部模具绑定原文，来源函数不得分页或截断。
     */
    @Select("SELECT mom_mdm.mom_route_engineering_molds_v1(#{tenant}, #{factory}, #{route})::text")
    String molds(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("route") String route);

    /** 仅靠目录兼容旧环境；已升级但缺跨域授权时应由发布明确报错。 */
    @Select("SELECT to_regprocedure('mom_mdm.mom_route_engineering_molds_506(bigint,text,text)') IS NOT NULL")
    boolean cavityLayoutsInstalled();

    /** 同快照读取原完整绑定及当前实际布局，纳入发布版本内容摘要。 */
    @Select("SELECT mom_mdm.mom_route_engineering_molds_506(#{tenant}, #{factory}, #{route})::text")
    String moldsWithCavities(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("route") String route);

    /** 兼容未安装工序定额表的环境。已安装时配置读取失败须阻断工程封存。 */
    @Select("SELECT to_regclass('mom_mdm.mdm_procedure_labor_quota') IS NOT NULL")
    boolean laborQuotaInstalled();

    /**
     * 按已锁定的原工序主键和实际工厂读取唯一配置。未配置返回空，读到多条由 MyBatis 拒绝。
     *
     * @param tenant 路线发布的实际租户
     * @param factory 路线发布的实际工厂
     * @param procedureId 已锁定的原工序主键
     * @return 同组织工序已保存的定额，未配置时返回null
     */
    @ConstructorArgs({
            @Arg(column = "setup_people", javaType = Integer.class),
            @Arg(column = "setup_rule", javaType = String.class),
            @Arg(column = "run_people", javaType = Integer.class),
            @Arg(column = "run_basis", javaType = String.class)
    })
    @Select("""
            SELECT setup_people, setup_rule, run_people, run_basis
            FROM mom_mdm.mdm_procedure_labor_quota
            WHERE tenant_id = #{tenant} AND factory_code = #{factory} AND procedure_id = #{procedureId}
            """)
    MdmProcedureLaborQuotaDTO laborQuota(@Param("tenant") Long tenant, @Param("factory") String factory,
                                         @Param("procedureId") Long procedureId);
}
