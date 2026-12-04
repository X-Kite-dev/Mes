package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.dto.AndonExceptionTypeCommand;
import com.kitex.mom.mes.dto.AndonFaultOptions;
import com.kitex.mom.mes.dto.AndonFaultOptions.Item;
import com.kitex.mom.mes.dto.AndonFaultOptions.Mode;
import com.kitex.mom.mes.entity.MesAndonExceptionTypeEntity;
import com.kitex.mom.mes.entity.MesAndonHandleConfigEntity;
import com.kitex.mom.mes.mapper.MesAndonExceptionTypeMapper;
import com.kitex.mom.mes.mapper.MesAndonHandleConfigMapper;
import com.kitex.mom.mes.service.MesAndonExceptionTypeService;
import com.kitex.mom.tpm.dto.TpmAndonFaultDirectory;
import com.kitex.mom.tpm.feign.RemoteTpmAndonFaultService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/**
 * 管理当前工厂的安灯异常规则。MES 按类型决定是否采集分类，分类身份及名称来自 TPM。
 */
@Service
@RequiredArgsConstructor
public class MesAndonExceptionTypeServiceImpl extends ServiceImpl<MesAndonExceptionTypeMapper, MesAndonExceptionTypeEntity>
        implements MesAndonExceptionTypeService {

    private final MesActualFactoryAccessService factoryAccess;
    private final MesAndonHandleConfigMapper handleConfigs;
    private final RemoteTpmAndonFaultService directory;

    /** {@inheritDoc} */
    @Override
    public String authorizeFactory(String accessLevel) {
        return factoryAccess.require(accessLevel);
    }

    /** {@inheritDoc} */
    @Override
    public MesAndonExceptionTypeEntity readType(Long id) {
        return byId(scope("read"), id, false);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void createType(AndonExceptionTypeCommand command) {
        Scope scope = scope("write");
        require(command != null && command.id() == null, "新增安灯异常类型不能指定原主键");
        var type = new MesAndonExceptionTypeEntity();
        type.setTenantId(scope.tenant());
        type.setFactoryCode(scope.factory());
        type.setDelFlag("0");
        type.setCreateByName(SecurityUtils.getUser().getName());
        apply(scope, type, command, true);
        require(save(type), "安灯异常类型未保存");
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateType(AndonExceptionTypeCommand command) {
        Scope scope = scope("write");
        require(command != null, "安灯异常类型不能为空");
        var type = byId(scope, command.id(), true);
        apply(scope, type, command, false);
        require(updateById(type), "安灯异常类型未更新，请重新读取");
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void removeTypes(List<Long> ids) {
        Scope scope = scope("write");
        require(ids != null && !ids.isEmpty() && ids.stream().allMatch(id -> id != null && id > 0),
                "请选择当前工厂的安灯异常类型");
        for (Long id : ids.stream().distinct().sorted().toList()) {
            var type = byId(scope, id, true);
            requireUnused(scope, type.getCode());
            require(removeById(type.getId()), "安灯异常类型未删除，请重新读取");
        }
    }

    /** {@inheritDoc} */
    @Override
    public AndonFaultOptions faultOptions(String typeCode) {
        Scope scope = scope("read");
        var type = byCode(scope, typeCode, "LIMIT 2");
        Mode mode = storedMode(type.getFaultClassMode());
        var items = mode == Mode.OPTIONAL || mode == Mode.REQUIRED ? directory(scope, null) : List.<Item>of();
        return new AndonFaultOptions(type.getCode(), mode, items);
    }

    /** {@inheritDoc} */
    @Override
    public MesAndonExceptionTypeEntity lockForHandleConfig(String typeCode) {
        return byCode(scope("write"), typeCode, "LIMIT 2 FOR UPDATE");
    }

    /** {@inheritDoc} */
    @Override
    public AndonFaultOptions.Selection acceptFault(String typeCode, String faultCode, String faultName,
                                                   String authorizedFactory) {
        Scope scope = new Scope(TenantContextHolder.getTenantId(), authorizedFactory);
        var type = byCode(scope, typeCode, "LIMIT 2 FOR SHARE");
        Mode mode = storedMode(type.getFaultClassMode());
        if (StrUtil.isBlank(faultCode)) {
            require(StrUtil.isBlank(faultName), "请选择真实故障分类");
            require(mode != Mode.REQUIRED, "当前异常类型必须选择故障分类");
            return new AndonFaultOptions.Selection(type.getName(), mode, null);
        }
        require(mode != Mode.NONE, "当前异常类型不采集故障分类，请重新选择异常类型");
        Long faultId = positiveId(faultCode);
        var items = directory(scope, faultId);
        require(items.size() == 1 && faultCode.equals(items.get(0).id()),
                "原故障分类在当前工厂已不可用，请重新选择");
        return new AndonFaultOptions.Selection(type.getName(), mode, items.get(0));
    }

    /** 配置行与安灯受理共同使用真实的租户和工厂编码。 */
    private LambdaQueryWrapper<MesAndonExceptionTypeEntity> query(Scope scope) {
        return new LambdaQueryWrapper<MesAndonExceptionTypeEntity>()
                .eq(MesAndonExceptionTypeEntity::getTenantId, scope.tenant())
                .eq(MesAndonExceptionTypeEntity::getFactoryCode, scope.factory());
    }

    private MesAndonExceptionTypeEntity byId(Scope scope, Long id, boolean lock) {
        require(id != null && id > 0, "请提供有效的安灯异常类型主键");
        var row = getOne(query(scope).eq(MesAndonExceptionTypeEntity::getId, id).last(lock, "FOR UPDATE"));
        require(row != null, "当前工厂未找到原安灯异常类型");
        return row;
    }

    /** 精确读取单个异常类型。写入处理配置用排他锁，安灯受理用共享锁。 */
    private MesAndonExceptionTypeEntity byCode(Scope scope, String code, String lockClause) {
        require(StrUtil.isNotBlank(code) && code.length() <= 30, "请输入有效的安灯异常编码");
        var rows = list(query(scope).eq(MesAndonExceptionTypeEntity::getCode, code)
                .last(lockClause));
        require(!rows.isEmpty(), "当前工厂未配置此安灯异常类型");
        require(rows.size() == 1, "当前工厂有重复的安灯异常编码，请先核对类型配置");
        var type = rows.get(0);
        require(StrUtil.isNotBlank(type.getName()), "当前安灯异常类型缺少名称");
        return type;
    }

    /** 只应用允许维护的字段；老客户端省略采集方式时保留原值。 */
    private void apply(Scope scope, MesAndonExceptionTypeEntity type, AndonExceptionTypeCommand command,
                       boolean creating) {
        String code = StrUtil.trim(command.code());
        String name = StrUtil.trim(command.name());
        require(StrUtil.isNotBlank(code) && code.length() <= 30, "异常编码不能为空且不能超过30字");
        require(StrUtil.isNotBlank(name) && name.length() <= 50, "异常名称不能为空且不能超过50字");
        require(command.remark() == null || command.remark().length() <= 200, "备注不能超过200字");

        if (creating || !Objects.equals(type.getCode(), code)) {
            baseMapper.lockTypeCode("MES_ANDON_TYPE:" + scope.tenant() + ":" + scope.factory() + ":" + code);
            require(!exists(query(scope).eq(MesAndonExceptionTypeEntity::getCode, code)),
                    "当前工厂已存在此安灯异常编码");
            if (!creating) {
                requireUnused(scope, type.getCode());
            }
        }

        String bench = command.benchShow() != null ? command.benchShow() : type.getBenchShow();
        if (creating && bench == null) {
            bench = "1";
        }
        require(bench == null || "0".equals(bench) || "1".equals(bench), "工站展示请选择是或否");
        String policy = command.faultClassMode();
        if (policy != null) {
            Mode mode = storedMode(policy);
            require(mode != Mode.LEGACY, "请选择有效的故障分类采集方式");
            if (mode == Mode.REQUIRED && !Objects.equals(type.getFaultClassMode(), policy)) {
                require(!directory(scope, null).isEmpty(), "请先在当前工厂维护有效的 TPM 故障分类");
            }
            type.setFaultClassMode(mode.name());
        } else if (creating) {
            type.setFaultClassMode(Mode.NONE.name());
        }

        type.setCode(code);
        type.setName(name);
        type.setBenchShow(bench);
        type.setRemark(command.remark());
    }

    private void requireUnused(Scope scope, String code) {
        var filters = new LambdaQueryWrapper<MesAndonHandleConfigEntity>()
                .eq(MesAndonHandleConfigEntity::getTenantId, scope.tenant())
                .eq(MesAndonHandleConfigEntity::getFactoryCode, scope.factory())
                .eq(MesAndonHandleConfigEntity::getTypeCode, code);
        require(!handleConfigs.exists(filters), "已有安灯处理配置使用此异常编码，请先调整原处理配置");
    }

    /** TPM 自行核定访问权限，MES 再核回执组织与分类主键。 */
    private List<Item> directory(Scope scope, Long faultId) {
        R<TpmAndonFaultDirectory> response;
        try {
            response = directory.directory(faultId);
        } catch (RuntimeException ex) {
            throw new CheckedException("当前工厂故障分类暂时无法读取，请检查 TPM 后重试", ex);
        }
        require(response != null && response.isOk() && response.getData() != null,
                "当前工厂故障分类暂时无法读取，请检查 TPM 后重试");
        var data = response.getData();
        require(Objects.equals(scope.tenant().toString(), data.tenantId()) && Objects.equals(scope.factory(), data.factoryCode())
                        && data.items() != null,
                "故障分类目录不属于当前实际工厂");
        var seen = new HashSet<String>();
        for (var item : data.items()) {
            require(item != null && StrUtil.isNotBlank(item.name()) && item.name().length() <= 100,
                    "TPM 故障分类名称缺失或超过100字，请核对原档案");
            Long id = positiveId(item.id());
            require(seen.add(item.id()) && (faultId == null || faultId.equals(id)),
                    "TPM 故障分类返回的原主键不一致");
        }
        return data.items().stream().map(item -> new Item(item.id(), item.name())).toList();
    }

    private Mode storedMode(String value) {
        if (value == null) {
            return Mode.LEGACY;
        }
        try {
            return Mode.valueOf(value);
        } catch (IllegalArgumentException ex) {
            throw new CheckedException("此异常类型的故障分类规则无效，请核对配置", ex);
        }
    }

    private Long positiveId(String value) {
        require(value != null && value.matches("[1-9][0-9]{0,18}"), "请选择当前工厂的有效故障分类");
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ex) {
            throw new CheckedException("请选择当前工厂的有效故障分类", ex);
        }
    }

    private Scope scope(String level) {
        String factory = authorizeFactory(level);
        return new Scope(TenantContextHolder.getTenantId(), factory);
    }

    private void require(boolean condition, String message) {
        if (!condition) {
            throw new CheckedException(message);
        }
    }

    /** 已核准的操作组织。 */
    private record Scope(Long tenant, String factory) {
    }
}
