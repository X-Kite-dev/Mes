package com.kitex.mom.mdm.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.kitex.mom.mdm.dto.MdmReportRuleOption;
import com.kitex.mom.mdm.entity.MdmFactoryModelEntity;
import com.kitex.mom.mdm.vo.MdmFactoryModelAncestorVO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 工厂建模 Mapper 接口
 *
 * @author claude
 * @date 2025-07-30
 */
@Mapper
public interface MdmFactoryModelMapper extends BaseMapper<MdmFactoryModelEntity> {

    /**
     * 根据父节点ID查询子节点列表
     */
    List<MdmFactoryModelEntity> selectByParentId(@Param("parentId") Long parentId);

    /**
     * 查询指定级别的所有节点
     */
    List<MdmFactoryModelEntity> selectByLevel(@Param("level") Integer level);

    /**
     * 查询指定类型的所有节点
     */
    List<MdmFactoryModelEntity> selectByType(@Param("type") String type);

    /**
     * 按已校验的登录租户和用户查找可读工厂。查询自身限定组织，切换工厂时不受上一工厂的请求头影响。
     *
     * @param tenantId 当前登录租户
     * @param userId 当前实名用户
     * @return 编码唯一且具有有效授权的启用工厂
     */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    List<MdmFactoryModelEntity> selectAuthorizedFactories(@Param("tenantId") Long tenantId,
                                                         @Param("userId") Long userId);

    /**
     * 沿已确认的工厂根节点和启用祖先查询同租户指定类型子节点。
     *
     * @param tenantId  实际登录租户
     * @param factoryId 已授权且唯一的工厂节点主键
     * @param type      目标节点类型
     * @return 工厂树内符合条件的启用节点
     */
    List<MdmFactoryModelEntity> selectEnabledFactoryDescendantsByType(@Param("tenantId") Long tenantId,
                                                                      @Param("factoryId") Long factoryId,
                                                                      @Param("type") String type);

    /** 按已授权工厂根查询同租户启用的生产位置，工位编码保留全部匹配以识别重号。 */
    List<MdmFactoryModelAncestorVO> selectDispatchStations(@Param("tenantId") Long tenantId,
                                                           @Param("factoryId") Long factoryId,
                                                           @Param("stationCode") String stationCode);

    /** 按编码或名称检索已授权工厂主档；精确查询保留重码以供 MES 拒绝歧义。 */
    List<MdmReportRuleOption> reportRuleOptions(@Param("tenantId") Long tenantId,
            @Param("factoryId") Long factoryId, @Param("factoryCode") String factoryCode,
            @Param("kind") String kind, @Param("keyword") String keyword, @Param("exact") boolean exact);

    /**
     * 根据节点ID查询所有子孙节点
     */
    List<MdmFactoryModelEntity> selectDescendants(@Param("nodeId") Long nodeId);

    /**
     * 根据节点ID查询所有祖先节点
     */
    List<MdmFactoryModelEntity> selectAncestors(@Param("nodeId") Long nodeId);

    /**
     * 检查节点编码是否重复
     */
    int countByCode(@Param("code") String code, @Param("excludeId") Long excludeId);

    /**
     * 查询树形结构数据
     */
    List<MdmFactoryModelEntity> selectTreeList();
}
