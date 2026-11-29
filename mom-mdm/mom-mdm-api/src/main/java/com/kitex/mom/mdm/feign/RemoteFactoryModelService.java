package com.kitex.mom.mdm.feign;

import com.kitex.mom.mdm.dto.MdmReportRuleOption;
import com.kitex.common.core.util.R;
import com.kitex.mom.mdm.Constants;
import com.kitex.mom.mdm.vo.MdmFactoryModelAncestorVO;
import com.kitex.mom.mdm.vo.MdmFactoryModelTreeVO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

/**
 * 工厂建模远程调用接口
 *
 * @author claude
 * @date 2025-07-30
 */
@FeignClient(value = Constants.Name, contextId = "remoteFactoryModelService")
public interface RemoteFactoryModelService {

    /** 规则保存、启用前使用操作者的组织和编辑权限精确验证主档。 */
    @GetMapping("/factory-model/report-rule-options")
    R<List<MdmReportRuleOption>> reportRuleOptions(@RequestParam("factoryCode") String factoryCode,
            @RequestParam("kind") String kind, @RequestParam("keyword") String keyword, @RequestParam("exact") boolean exact);

    /**
     * 获取工厂建模树形结构
     */
    @GetMapping("/mdm/factory-model/tree")
    R<List<MdmFactoryModelTreeVO>> getFactoryModelTree(@RequestParam(required = false) String factoryCode);

    /**
     * 根据父节点ID获取子节点列表
     */
    @GetMapping("/mdm/factory-model/children")
    R<List<MdmFactoryModelTreeVO>> getChildrenByParentId(@RequestParam(required = false) Long parentId,
                                                         @RequestParam(required = false) String factoryCode);

    /**
     * 根据级别获取节点列表
     */
    @GetMapping("/mdm/factory-model/by-level")
    R<List<MdmFactoryModelTreeVO>> getNodesByLevel(@RequestParam Integer level,
                                                   @RequestParam(required = false) String factoryCode);

    /**
     * 按当前授权工厂查询指定类型的启用节点，返回由实际工厂树确定的归属。
     * Feign 直连 MDM，此路径不含网关的应用前缀。
     *
     * @param type        工厂建模节点类型
     * @param factoryCode 与当前请求工厂一致的工厂编码
     * @return 该工厂下的节点列表
     */
    @GetMapping("/factory-model/by-type/scoped")
    R<List<MdmFactoryModelTreeVO>> getNodesByType(@RequestParam("type") String type,
                                                  @RequestParam("factoryCode") String factoryCode);

    /**
     * 派工时按实名工厂权限读取当前启用的工位及实际车间、产线。
     * @param factoryCode 与登录上下文一致的工厂编码
     * @return 可与工程冻结身份对照的完整位置
     */
    default R<List<MdmFactoryModelAncestorVO>> dispatchStations(String factoryCode) {
        return dispatchStations(factoryCode, null);
    }

    /** 单站核验按精确编码取全部匹配，保留同码歧义。未指定编码时返回当前授权工厂的位置。 */
    @GetMapping("/factory-model/dispatch-stations")
    R<List<MdmFactoryModelAncestorVO>> dispatchStations(@RequestParam("factoryCode") String factoryCode,
                                                        @RequestParam(value = "stationCode", required = false) String stationCode);

    /**
     * 获取节点的完整路径
     */
    @GetMapping("/mdm/factory-model/{id}/path")
    R<String> getNodePath(@PathVariable Long id);

    /**
     * 根据路径查找节点
     */
    @GetMapping("/mdm/factory-model/find-by-path")
    R<Long> getNodeByPath(@RequestParam String path,
                          @RequestParam(required = false) String factoryCode);

    /**
     * 验证节点编码是否重复
     */
    @GetMapping("/mdm/factory-model/validate-code")
    R<Boolean> validateNodeCode(@RequestParam String code,
                                @RequestParam(required = false) String factoryCode,
                                @RequestParam(required = false) Long excludeId);
}
