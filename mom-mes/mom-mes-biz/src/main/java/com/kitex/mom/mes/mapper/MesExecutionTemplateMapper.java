package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.common.data.datascope.MomBaseMapper;
import com.kitex.mom.mes.entity.MesExecutionTemplateEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Set;

/**
 * 生产执行模板数据访问。
 */
@Mapper
public interface MesExecutionTemplateMapper extends MomBaseMapper<MesExecutionTemplateEntity> {

    /**
     * 同一模板编码的版本创建与发布必须串行。
     */
    @Select("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(CONCAT('MES"
            + "_EXECUTION_TEMPLATE:', #{factoryCode}, ':', #{templateCode}), "
            + "0))")
    Integer lockTemplate(@Param("factoryCode") String factoryCode, @Param("templateCode") String templateCode);

    /**
     * 同租户工厂内的发布/退役串行，避免不同模板编码同时绕过冲突查询。
     */
    @Select("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(CONCAT('MES"
            + "_EXECUTION_TEMPLATE_PUBLICATION:', #{tenantId}, ':', "
            + "#{factoryCode}), 0))")
    Integer lockPublication(@Param("tenantId") Long tenantId, @Param("factoryCode") String factoryCode);

    /**
     * 当前工程候选仅用于发布校验；执行仍只读原工单完整冻结图。
     */
    @Select("SELECT mom_mes.mom_identifier_template_nodes_290(#{tenantId}, "
            + "#{factoryCode}, #{processRouteCode})::text")
    String templateNodes(@Param("tenantId") Long tenantId, @Param("factoryCode") String factoryCode,
                         @Param("processRouteCode") String processRouteCode);

    /** 当前库有装配业务保护入口后，才可调用完整运行目录检查。 */
    @Select("SELECT to_regprocedure('mom_mes.assembly_slot_execution_ready_496()') IS NOT NULL")
    Boolean assemblySlotFunctionInstalled();

    /** 发布和派工阶段核实并发占用、报工及冲销守卫是否完整。 */
    @Select("SELECT mom_mes.assembly_slot_execution_ready_496()")
    Boolean assemblySlotReady();

    /** 从实际工厂核可逐件跟踪的物料及原生单位，活档存在歧义时不进入槽位候选。 */
    @InterceptorIgnore(tenantLine = "true")
    @Select("""
            <script>
            SELECT material_code AS "materialCode", min(basic_unit) AS unit
            FROM mom_mdm.mdm_material
            WHERE tenant_id = #{tenant} AND factory_code = #{factory} AND del_flag = '0'
              AND material_code IN
              <foreach collection="codes" item="code" open="(" separator="," close=")">#{code}</foreach>
            GROUP BY material_code
            HAVING count(*) = 1 AND bool_and(status IS TRUE AND serial_managed IS TRUE)
            </script>
            """)
    List<SerialMaterial> assemblySerialMaterials(@Param("tenant") Long tenant, @Param("factory") String factory,
                                                  @Param("codes") Set<String> materialCodes);

    /** 已核定的单件管理物料及其基本单位。 */
    record SerialMaterial(String materialCode, String unit) {
    }
}
