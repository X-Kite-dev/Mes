package com.kitex.mom.mes.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.kitex.mom.mes.dto.AndonExceptionTypeCommand;
import com.kitex.mom.mes.dto.AndonFaultOptions;
import com.kitex.mom.mes.entity.MesAndonExceptionTypeEntity;

import java.util.List;

/** 安灯异常类型管理及发起时的故障分类规则。 */
public interface MesAndonExceptionTypeService extends IService<MesAndonExceptionTypeEntity> {

    /** 按当前实名的工厂权限返回实际工厂，模板和记录不得借用其他工厂的编码。 */
    String authorizeFactory(String accessLevel);

    /** 查询当前工厂的原异常类型，找不到或不属于当前组织时拒绝。 */
    MesAndonExceptionTypeEntity readType(Long id);

    /** 在当前工厂创建异常类型，编码重复和必选模式无有效分类时拒绝。 */
    void createType(AndonExceptionTypeCommand command);

    /** 维护当前工厂的异常类型；处理配置引用期间保持异常编码可用。 */
    void updateType(AndonExceptionTypeCommand command);

    /** 删除当前工厂未被安灯处理配置引用的类型。既有事件仍使用其原快照。 */
    void removeTypes(List<Long> ids);

    /** 用精确异常类型编码查规则，以及本厂实际可选的 TPM 分类。 */
    AndonFaultOptions faultOptions(String typeCode);

    /** 在处理配置保存事务中锁定本厂实际异常类型，避免同时删改其编码。 */
    MesAndonExceptionTypeEntity lockForHandleConfig(String typeCode);

    /**
     * 在新安灯的受理事务内核定分类，保存实时目录的分类名称。
     *
     * @param typeCode 当前工厂内的原异常编码
     * @param faultCode 可空的 TPM 主键文本
     * @param faultName 旧客户端的名称字段，仅判断是否缺主键
     * @param authorizedFactory 创建安灯时已取得写入权限的工厂
     * @return 当前类型和选中分类的受理快照
     */
    AndonFaultOptions.Selection acceptFault(String typeCode, String faultCode, String faultName, String authorizedFactory);
}
