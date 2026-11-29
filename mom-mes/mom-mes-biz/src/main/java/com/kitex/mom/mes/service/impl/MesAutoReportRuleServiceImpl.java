package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.kitex.mom.mdm.feign.RemoteFactoryModelService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.entity.MesCounterBaselineCase;
import com.kitex.mom.mes.mapper.MesCounterBaselineCaseMapper;
import com.kitex.mom.mes.entity.MesAutoReportEventEntity;
import com.kitex.mom.mes.entity.MesAutoReportRuleEntity;
import com.kitex.mom.mes.enums.AutoReportQuantityModeEnum;
import com.kitex.mom.mes.mapper.MesAutoReportEventMapper;
import com.kitex.mom.mes.mapper.MesAutoReportRuleMapper;
import com.kitex.mom.mes.service.MesAutoReportRuleService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Objects;

/** 维护当前工厂的设备事件换算规则，已运行的计数与派工归属只允许由正式事件或基线交接推进。 */
@Service
@RequiredArgsConstructor
public class MesAutoReportRuleServiceImpl extends ServiceImpl<MesAutoReportRuleMapper, MesAutoReportRuleEntity>
        implements MesAutoReportRuleService {

    private final MesAutoReportEventMapper eventMapper;
    private final MesActualFactoryAccessService access;
    private final RemoteFactoryModelService references;
    private final MesCounterBaselineCaseMapper baselines;
    private final MesDeviceSamplingWindow samplingWindow;

    @Override
    public IPage<MesAutoReportRuleEntity> queryPage(Page<MesAutoReportRuleEntity> page,
                                                    MesAutoReportRuleEntity query) {
        String factory = access.require("read");
        LambdaQueryWrapper<MesAutoReportRuleEntity> wrapper = new LambdaQueryWrapper<MesAutoReportRuleEntity>()
                .eq(MesAutoReportRuleEntity::getFactoryCode, factory);
        if (query != null) {
            wrapper.like(StrUtil.isNotBlank(query.getRuleCode()), MesAutoReportRuleEntity::getRuleCode, query.getRuleCode())
                    .like(StrUtil.isNotBlank(query.getRuleName()), MesAutoReportRuleEntity::getRuleName, query.getRuleName())
                    .eq(StrUtil.isNotBlank(query.getDeviceCode()), MesAutoReportRuleEntity::getDeviceCode, query.getDeviceCode())
                    .eq(StrUtil.isNotBlank(query.getEventIdentifier()), MesAutoReportRuleEntity::getEventIdentifier,
                            query.getEventIdentifier())
                    .eq(query.getEnabled() != null, MesAutoReportRuleEntity::getEnabled, query.getEnabled());
        }
        wrapper.orderByDesc(MesAutoReportRuleEntity::getEnabled)
                .orderByAsc(MesAutoReportRuleEntity::getDeviceCode)
                .orderByAsc(MesAutoReportRuleEntity::getEventIdentifier);
        return page(page, wrapper);
    }

    @Override
    public MesAutoReportRuleEntity byCode(String ruleCode) {
        String factory = access.require("read");
        if (StrUtil.isBlank(ruleCode)) {
            throw new CheckedException("请输入要核对的规则编码");
        }
        return getOne(new LambdaQueryWrapper<MesAutoReportRuleEntity>()
                .eq(MesAutoReportRuleEntity::getTenantId, TenantContextHolder.getTenantId())
                .eq(MesAutoReportRuleEntity::getFactoryCode, factory)
                .eq(MesAutoReportRuleEntity::getRuleCode, ruleCode.trim()));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public MesAutoReportRuleEntity saveRule(MesAutoReportRuleEntity input) {
        String factory = access.require("write");
        validate(input);
        MesAutoReportRuleEntity existing = input.getId() == null ? null : locked(input.getId(), factory);
        if (input.getId() != null && existing == null) {
            throw new CheckedException("自动报工规则不存在");
        }
        long sameCode = count(new LambdaQueryWrapper<MesAutoReportRuleEntity>()
                .eq(MesAutoReportRuleEntity::getRuleCode, input.getRuleCode().trim())
                .ne(input.getId() != null, MesAutoReportRuleEntity::getId, input.getId()));
        if (sameCode > 0) {
            throw new CheckedException("自动报工规则编码已存在");
        }
        if (existing != null && Boolean.TRUE.equals(existing.getEnabled()) && identityChanged(existing, input)) {
            throw new CheckedException("启用中的规则不能修改设备、事件、数量模式或限定工序，请先停用");
        }
        normalize(input);
        input.setTenantId(TenantContextHolder.getTenantId());
        input.setFactoryCode(factory);
        input.setCreateBy(existing == null ? null : existing.getCreateBy());
        input.setCreateTime(existing == null ? null : existing.getCreateTime());
        input.setDelFlag(existing == null ? "0" : existing.getDelFlag());
        input.setUpdateBy(null);
        input.setUpdateTime(null);
        if (existing != null) {
            ensureNoPending(existing.getId());
            if (!Objects.equals(existing.getRuleCode(), input.getRuleCode())) {
                throw new CheckedException("既有规则编码不可改写");
            }
            if (Boolean.TRUE.equals(existing.getEnabled()) && conversionChanged(existing, input)) {
                throw new CheckedException("启用中不能改换算规则，请先停用");
            }
            boolean used = existing.getLastEventTime() != null || existing.getCounterBaselineCaseId() != null
                    || eventMapper.selectCount(new LambdaQueryWrapper<MesAutoReportEventEntity>().eq(MesAutoReportEventEntity::getRuleId, existing.getId())) > 0;
            if (used && conversionChanged(existing, input)) {
                throw new CheckedException("已有事件/基线的设备、范围、计数方式或倍率不可覆盖，请另建规则并重新交接基线");
            }
        }
        // 旧档停用、改名称仍可办理。新引用、改引用、重新启用时须按当前工厂重新选码。
        boolean activating = Boolean.TRUE.equals(input.getEnabled())
                && (existing == null || !Boolean.TRUE.equals(existing.getEnabled()));
        if (existing == null || identityChanged(existing, input) || activating) {
            verifyReferences(factory, input);
        }
        if (Boolean.TRUE.equals(input.getEnabled())) {
            if (existing == null && "CUMULATIVE".equals(input.getQuantityMode())) {
                throw new CheckedException("新增累计规则请先停用保存，完成基线交接后启用");
            }
            if (existing != null) {
                assertBaseline(existing, input.getQuantityMode());
            }
            ensureNoActiveConflict(input);
        }
        if (existing == null) {
            clearRuntimeState(input);
            if (!save(input)) {
                throw new CheckedException("设备报工规则未保存，请按规则编码核对");
            }
        } else {
            // 显式写入可空配置，清除限定工位、工序和单次上限时也须落库。运行指针从不从表单写回。
            var changes = new LambdaUpdateWrapper<MesAutoReportRuleEntity>()
                    .eq(MesAutoReportRuleEntity::getTenantId, input.getTenantId())
                    .eq(MesAutoReportRuleEntity::getFactoryCode, factory)
                    .eq(MesAutoReportRuleEntity::getId, existing.getId())
                    .set(MesAutoReportRuleEntity::getRuleName, input.getRuleName())
                    .set(MesAutoReportRuleEntity::getDeviceCode, input.getDeviceCode())
                    .set(MesAutoReportRuleEntity::getEventIdentifier, input.getEventIdentifier())
                    .set(MesAutoReportRuleEntity::getRouteCode, input.getRouteCode())
                    .set(MesAutoReportRuleEntity::getWorksiteCode, input.getWorksiteCode())
                    .set(MesAutoReportRuleEntity::getQuantityMode, input.getQuantityMode())
                    .set(MesAutoReportRuleEntity::getQuantityMultiplier, input.getQuantityMultiplier())
                    .set(MesAutoReportRuleEntity::getPulseQuantity, input.getPulseQuantity())
                    .set(MesAutoReportRuleEntity::getMaxSingleQuantity, input.getMaxSingleQuantity())
                    .set(MesAutoReportRuleEntity::getMaxEventDelayMinutes, input.getMaxEventDelayMinutes())
                    .set(MesAutoReportRuleEntity::getEnabled, input.getEnabled());
            if (!update(new MesAutoReportRuleEntity(), changes)) {
                throw new CheckedException("原设备规则未更新，请按原编码核对");
            }
        }
        return getById(input.getId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public MesAutoReportRuleEntity changeStatus(Long id, boolean enabled) {
        String factory = access.require("write");
        MesAutoReportRuleEntity rule = id == null ? null : locked(id, factory);
        if (rule == null) {
            throw new CheckedException("自动报工规则不存在");
        }
        if (enabled) {
            ensureNoPending(id);
            assertBaseline(rule, rule.getQuantityMode());
            verifyReferences(factory, rule);
            validate(rule);
            ensureNoActiveConflict(rule);
        }
        rule.setEnabled(enabled);
        if (!updateById(rule)) {
            throw new CheckedException("设备规则启停未保存，请按原规则核对状态");
        }
        return getById(id);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteRule(Long id) {
        String factory = access.require("write");
        MesAutoReportRuleEntity rule = id == null ? null : locked(id, factory);
        if (rule == null) {
            return;
        }
        if (Boolean.TRUE.equals(rule.getEnabled())) {
            throw new CheckedException("启用中的自动报工规则不能删除，请先停用");
        }
        if (baselines.selectCount(new LambdaQueryWrapper<MesCounterBaselineCase>().eq(MesCounterBaselineCase::getRuleId, id)) > 0)
            throw new CheckedException("规则已有基线交接历史，不可删除");
        Long successCount = eventMapper.selectCount(new LambdaQueryWrapper<MesAutoReportEventEntity>()
                .eq(MesAutoReportEventEntity::getRuleId, id));
        if (successCount != null && successCount > 0) {
            throw new CheckedException("规则已有处理事件，为保证追溯不能删除，可保持停用");
        }
        removeById(id);
    }

    /** 新增规则尚无正式计数历史，即使请求带有这些字段也不得写入。 */
    private void clearRuntimeState(MesAutoReportRuleEntity input) {
        input.setLastCounterValue(null);
        input.setLastEventTime(null);
        input.setLastSourceEventId(null);
        input.setCounterArrangeCode(null);
        input.setCounterBaselineCaseId(null);
        input.setLastCounterEventId(null);
    }

    /** 启用前确认设备、可选工序和可选工位仍为本厂唯一有效主档。 */
    private void verifyReferences(String factory, MesAutoReportRuleEntity rule) {
        verifyReference(factory, "DEVICE", rule.getDeviceCode(), "设备");
        if (StrUtil.isNotBlank(rule.getRouteCode())) {
            verifyReference(factory, "PROCESS", rule.getRouteCode(), "工序");
        }
        if (StrUtil.isNotBlank(rule.getWorksiteCode())) {
            verifyReference(factory, "STATION", rule.getWorksiteCode(), "工位");
        }
    }

    private void verifyReference(String factory, String kind, String code, String label) {
        var reply = references.reportRuleOptions(factory, kind, code, true);
        if (reply == null || !reply.isOk() || reply.getData() == null) {
            throw new CheckedException("无法核对当前工厂的" + label + "档案");
        }
        var rows = reply.getData();
        if (rows.size() != 1 || rows.get(0) == null || !code.equals(rows.get(0).code())
                || !factory.equals(rows.get(0).factoryCode())) {
            throw new CheckedException(label + "编码 " + code + " 未唯一匹配当前工厂的启用档案");
        }
    }

    private void validate(MesAutoReportRuleEntity rule) {
        if (rule == null || StrUtil.isBlank(rule.getRuleCode()) || StrUtil.isBlank(rule.getRuleName())) {
            throw new CheckedException("规则编码和名称不能为空");
        }
        if (StrUtil.isBlank(rule.getDeviceCode()) || StrUtil.isBlank(rule.getEventIdentifier())) {
            throw new CheckedException("设备编码和事件标识不能为空");
        }
        AutoReportQuantityModeEnum mode;
        try {
            mode = AutoReportQuantityModeEnum.fromCode(rule.getQuantityMode());
        } catch (IllegalArgumentException exception) {
            throw new CheckedException(exception.getMessage());
        }
        BigDecimal multiplier = Objects.requireNonNullElse(rule.getQuantityMultiplier(), BigDecimal.ONE);
        if (multiplier.compareTo(BigDecimal.ZERO) <= 0) {
            throw new CheckedException("数量换算倍率必须大于0");
        }
        if (mode == AutoReportQuantityModeEnum.PULSE
                && (rule.getPulseQuantity() == null || rule.getPulseQuantity().compareTo(BigDecimal.ZERO) <= 0)) {
            throw new CheckedException("脉冲模式的单脉冲数量必须大于0");
        }
        if (rule.getMaxSingleQuantity() != null && rule.getMaxSingleQuantity().compareTo(BigDecimal.ZERO) <= 0) {
            throw new CheckedException("单次最大报工量必须大于0");
        }
        requirePrecision(multiplier, 8, "数量倍率");
        if (mode == AutoReportQuantityModeEnum.PULSE) {
            requirePrecision(rule.getPulseQuantity(), 8, "单脉冲数量");
        }
        if (rule.getMaxSingleQuantity() != null) {
            requirePrecision(rule.getMaxSingleQuantity(), 6, "单次最大报工量");
        }
        int delay = Objects.requireNonNullElse(rule.getMaxEventDelayMinutes(), 1440);
        if (delay < 1 || delay > 10080) {
            throw new CheckedException("允许事件延迟必须在1至10080分钟之间");
        }
    }

    /** PostgreSQL 的 numeric(20,scale) 会对超位小数取整，规则必须在保存前拒绝精度损失。 */
    private void requirePrecision(BigDecimal value, int scale, String label) {
        var exact = value.stripTrailingZeros();
        if (exact.scale() > scale || (long) exact.precision() - exact.scale() > 20 - scale) {
            throw new CheckedException(label + "最多允许" + (20 - scale) + "位整数和" + scale + "位小数");
        }
    }

    private void normalize(MesAutoReportRuleEntity rule) {
        rule.setRuleCode(rule.getRuleCode().trim());
        rule.setRuleName(rule.getRuleName().trim());
        rule.setDeviceCode(rule.getDeviceCode().trim());
        rule.setEventIdentifier(rule.getEventIdentifier().trim());
        rule.setQuantityMode(AutoReportQuantityModeEnum.fromCode(rule.getQuantityMode()).name());
        rule.setQuantityMultiplier(Objects.requireNonNullElse(rule.getQuantityMultiplier(), BigDecimal.ONE));
        rule.setCounterResetAllowed(Boolean.TRUE.equals(rule.getCounterResetAllowed()));
        rule.setMaxEventDelayMinutes(Objects.requireNonNullElse(rule.getMaxEventDelayMinutes(), 1440));
        rule.setRouteCode(StrUtil.blankToDefault(StrUtil.trim(rule.getRouteCode()), null));
        rule.setWorksiteCode(StrUtil.blankToDefault(StrUtil.trim(rule.getWorksiteCode()), null));
        rule.setEnabled(Boolean.TRUE.equals(rule.getEnabled()));
        if (!AutoReportQuantityModeEnum.PULSE.name().equals(rule.getQuantityMode())) {
            rule.setPulseQuantity(null);
        }
    }

    private boolean identityChanged(MesAutoReportRuleEntity before, MesAutoReportRuleEntity after) {
        return !Objects.equals(before.getDeviceCode(), StrUtil.trim(after.getDeviceCode()))
                || !Objects.equals(before.getEventIdentifier(), StrUtil.trim(after.getEventIdentifier()))
                || !Objects.equals(before.getQuantityMode(), AutoReportQuantityModeEnum.fromCode(after.getQuantityMode()).name())
                || !Objects.equals(StrUtil.blankToDefault(before.getRouteCode(), null),
                StrUtil.blankToDefault(StrUtil.trim(after.getRouteCode()), null))
                || !Objects.equals(StrUtil.blankToDefault(before.getWorksiteCode(), null),
                StrUtil.blankToDefault(StrUtil.trim(after.getWorksiteCode()), null));
    }

    private MesAutoReportRuleEntity locked(Long id, String factory) {
        baseMapper.lockRule(id);
        return getOne(new LambdaQueryWrapper<MesAutoReportRuleEntity>().eq(MesAutoReportRuleEntity::getId, id).eq(MesAutoReportRuleEntity::getFactoryCode, factory).last("FOR UPDATE"));
    }

    private void ensureNoPending(Long id) {
        if (baselines.selectCount(new LambdaQueryWrapper<MesCounterBaselineCase>().eq(MesCounterBaselineCase::getRuleId, id).eq(MesCounterBaselineCase::getStatus, "PENDING")) > 0)
            throw new CheckedException("基线正在复核，须先批准、驳回或撤回，不能编辑或启用规则");
    }

    private boolean conversionChanged(MesAutoReportRuleEntity a, MesAutoReportRuleEntity b) {
        return identityChanged(a, b)
                || !sameNumber(a.getQuantityMultiplier(), b.getQuantityMultiplier()) || !sameNumber(a.getPulseQuantity(), b.getPulseQuantity());
    }

    private boolean sameNumber(BigDecimal a, BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }

    private void assertBaseline(MesAutoReportRuleEntity rule, String requestedMode) {
        if (!"CUMULATIVE".equals(requestedMode)) {
            return;
        }
        var baseline = rule.getCounterBaselineCaseId() == null ? null : baselines.selectById(rule.getCounterBaselineCaseId());
        if (baseline == null || !"APPROVED".equals(baseline.getStatus())
                || !Objects.equals(baseline.getRuleId(), rule.getId())
                || !Objects.equals(baseline.getArrangeCode(), rule.getCounterArrangeCode())
                || rule.getLastCounterValue() == null || rule.getLastEventTime() == null || rule.getLastCounterEventId() == null) {
            throw new CheckedException("累计计数启用前须以真实事件和在产派工申请并独立批准基线；历史旧值不能自动认定归属");
        }
        samplingWindow.requireCounterActivation(rule, baseline.getEventTime());
    }

    private void ensureNoActiveConflict(MesAutoReportRuleEntity rule) {
        long conflicts = count(new LambdaQueryWrapper<MesAutoReportRuleEntity>()
                .eq(MesAutoReportRuleEntity::getDeviceCode, rule.getDeviceCode())
                .eq(MesAutoReportRuleEntity::getEventIdentifier, rule.getEventIdentifier())
                .eq(MesAutoReportRuleEntity::getEnabled, true)
                .ne(rule.getId() != null, MesAutoReportRuleEntity::getId, rule.getId()));
        if (conflicts > 0) {
            throw new CheckedException("同一设备和事件标识只能启用一条自动报工规则");
        }
    }
}
