package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.service.MomUser;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.common.barcode.api.feign.RemoteBarcodeService;
import com.kitex.mom.common.seq.api.feign.RemoteSeqConfigService;
import com.kitex.mom.mes.dto.MesWrapRepackCommand;
import com.kitex.mom.mes.dto.MesWrapUnpackCommand;
import com.kitex.mom.mes.entity.MesWrapEntity;
import com.kitex.mom.mes.entity.MesWrapOperationEntity;
import com.kitex.mom.mes.entity.MesWrapRecordEntity;
import com.kitex.mom.mes.entity.MesWrapRuleEntity;
import com.kitex.mom.mes.enums.MesWrapOperationTypeEnum;
import com.kitex.mom.mes.enums.MesWrapRecordStatusEnum;
import com.kitex.mom.mes.enums.MesWrapStatusEnum;
import com.kitex.mom.mes.enums.ReportModeEnum;
import com.kitex.mom.mes.service.MesWrapRecordService;
import com.kitex.mom.mes.mapper.MesWrapMapper;
import com.kitex.mom.mes.mapper.MesWrapOperationMapper;
import com.kitex.mom.mes.mapper.MesWrapRecordMapper;
import com.kitex.mom.mes.service.MesWrapRuleService;
import com.kitex.mom.mes.service.MesWrapService;
import lombok.AllArgsConstructor;
import lombok.SneakyThrows;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;

/**
 * 箱码管理
 *
 * @author kitex
 * @since 2025-03-25
 */
@Service
@AllArgsConstructor
public class MesWrapServiceImpl extends ServiceImpl<MesWrapMapper, MesWrapEntity> implements MesWrapService {

    private final RemoteBarcodeService remoteBarcodeService;
    private final MesWrapRuleService ruleService;
    private final RemoteSeqConfigService seqConfigService;
    private final MesWrapRecordMapper wrapRecordMapper;
    private final MesWrapOperationMapper wrapOperationMapper;
    private final MesWrapRecordService recordService;
    private final MesActualFactoryAccessService access;
    private final MesPackagingInboundGuard inboundGuard;

    /**
     * 生成箱码
     *
     * @param mesWrap
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @SneakyThrows
    public String addData(MesWrapEntity mesWrap) {
        String mesWrapCode;
        MesWrapRuleEntity rule = ruleService.getOne(new LambdaQueryWrapper<MesWrapRuleEntity>()
                .eq(MesWrapRuleEntity::getWrapCode, mesWrap.getRuleCode())
                .eq(MesWrapRuleEntity::getStatus, Boolean.TRUE)
                .orderByDesc(MesWrapRuleEntity::getCreateTime)
                .last(" limit 1"));
        if (rule == null || rule.getCapacity() == null || rule.getCapacity() <= 0) {
            throw new IllegalStateException("未找到有效包装规则或包装容量无效：" + mesWrap.getRuleCode());
        }
        if (mesWrap.getWrapCapacity() != null && !mesWrap.getWrapCapacity().equals(rule.getCapacity())) {
            throw new IllegalStateException("报工包装容量与当前启用包装规则不一致，请刷新任务后重试");
        }
        if (StrUtil.isNotEmpty(mesWrap.getTaskCode())) {
            JSONObject object = new JSONObject();
            object.set("boxCode", mesWrap.getTaskCode().length() > 2
                    ? mesWrap.getTaskCode().substring(2) : mesWrap.getTaskCode());
            object.append("capacity", rule.getCapacity());
            mesWrapCode = remoteBarcodeService.genBarcode(object, rule.getWrapCode()).getData();
        } else {
            mesWrapCode = seqConfigService.create("mes_wrap").getData();
        }
        if (StrUtil.isBlank(mesWrapCode)) {
            throw new IllegalStateException("箱码生成服务未返回有效箱码");
        }
        mesWrap.setWrapCode(mesWrapCode);
        mesWrap.setWrapCapacity(rule.getCapacity());
        if (StrUtil.isBlank(mesWrap.getStatus())) {
            mesWrap.setStatus(MesWrapStatusEnum.OPEN.name());
        }
        if (mesWrap.getCurrentQuantity() == null) {
            mesWrap.setCurrentQuantity(BigDecimal.ZERO);
        }
        if (!this.save(mesWrap)) {
            throw new IllegalStateException("包装主档必要写失败，整笔装箱回滚");
        }
        return mesWrapCode;
    }

    /**
     * 分页查询
     *
     * @param pageParam
     * @param query
     * @return
     */
    @Override
    public IPage<MesWrapEntity> queryPage(Page<MesWrapEntity> pageParam, MesWrapEntity query) {
        return baseMapper.queryPage(pageParam, query);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void unpack(MesWrapUnpackCommand command) {
        String factory = access.require("write");
        command.setRequestId(command.getRequestId().trim());
        command.setWrapCode(command.getWrapCode().trim());
        command.setReason(command.getReason().trim());
        lockOperation(command.getRequestId());
        MesWrapOperationEntity existing = findOperation(command.getRequestId(), factory);
        if (existing != null) {
            if (!MesWrapOperationTypeEnum.UNPACK.name().equals(existing.getOperationType())
                    || !command.getWrapCode().equals(existing.getSourceWrapCodes())
                    || !command.getReason().equals(existing.getReason())) {
                throw new IllegalStateException("请求号已用于其他包装操作");
            }
            return;
        }

        MesWrapEntity observed = productionBox(command.getWrapCode(), factory, false);
        if (observed == null) {
            throw new IllegalStateException("本工厂箱码不存在：" + command.getWrapCode());
        }
        var occupied = inboundGuard.lock(factory, observed.getTaskCode(), packed(factory, command.getWrapCode(), false));
        MesWrapEntity wrap = productionBox(command.getWrapCode(), factory, true);
        if (wrap == null || !Objects.equals(factory, wrap.getFactoryCode())) {
            throw new IllegalStateException("本工厂箱码不存在：" + command.getWrapCode());
        }
        if (MesWrapStatusEnum.UNPACKED.name().equals(wrap.getStatus())) {
            throw new IllegalStateException("该箱码已拆箱，请勿重复操作");
        }
        if (MesWrapStatusEnum.VOID.name().equals(wrap.getStatus())) {
            throw new IllegalStateException("作废箱码不能拆箱");
        }

        List<MesWrapRecordEntity> packedRecords = packed(factory, command.getWrapCode(), true);
        inboundGuard.requireAvailable(occupied, factory, wrap.getTaskCode(), packedRecords);
        if (packedRecords.isEmpty()) {
            throw new IllegalStateException("箱内没有可拆出的有效包装内容");
        }

        BigDecimal unpackQuantity = BigDecimal.ZERO;
        for (MesWrapRecordEntity record : packedRecords) {
            BigDecimal quantity = positive(record.getQuantity());
            unpackQuantity = unpackQuantity.add(quantity);
            record.setPackingStatus(MesWrapRecordStatusEnum.UNPACKED.name());
            record.setAvailableQuantity(quantity);
            record.setOperationRequestId(command.getRequestId());
            if (wrapRecordMapper.updateById(record) != 1) {
                throw new IllegalStateException("拆出的原装箱内容未更新，操作已回滚");
            }
        }
        wrap.setStatus(MesWrapStatusEnum.UNPACKED.name());
        wrap.setCurrentQuantity(BigDecimal.ZERO);
        wrap.setUnpackTime(LocalDateTime.now());
        if (!updateById(wrap)) {
            throw new IllegalStateException("原箱状态未更新，操作已回滚");
        }

        saveOperation(factory, command.getRequestId(), MesWrapOperationTypeEnum.UNPACK.name(),
                command.getWrapCode(), null, unpackQuantity, command.getReason(), packedRecords);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public String repack(MesWrapRepackCommand command) {
        String factory = access.require("write");
        String completed = lockedRepackReceipt(factory, command);
        if (completed != null) {
            return completed;
        }

        // 先观察来源和已装目标成员以确定工单锁域；取得工单锁后，实际更新仍使用逐行锁定的实物。
        List<Long> ids = command.getAllocations().stream().map(MesWrapRepackCommand.Allocation::getRecordId).toList();
        List<MesWrapRecordEntity> observed = new ArrayList<>(wrapRecordMapper.selectList(
                new LambdaQueryWrapper<MesWrapRecordEntity>()
                        .eq(MesWrapRecordEntity::getTenantId, TenantContextHolder.getTenantId())
                        .eq(MesWrapRecordEntity::getFactoryCode, factory)
                        .in(MesWrapRecordEntity::getId, ids)));
        MesWrapEntity expectedTarget = null;
        if (StrUtil.isNotBlank(command.getTargetWrapCode())) {
            expectedTarget = productionBox(command.getTargetWrapCode(), factory, false);
            if (expectedTarget == null) {
                throw new IllegalStateException("本工厂目标箱码不存在：" + command.getTargetWrapCode());
            }
            observed.addAll(packed(factory, command.getTargetWrapCode(), false));
        }
        var occupied = inboundGuard.lock(factory, expectedTarget == null ? null : expectedTarget.getTaskCode(), observed);
        List<MesWrapRecordEntity> sources = new ArrayList<>();
        Set<String> sourceWrapCodes = new LinkedHashSet<>();
        BigDecimal total = BigDecimal.ZERO;
        MesWrapRecordEntity template = null;
        Set<Long> requestedRecordIds = new LinkedHashSet<>();
        for (MesWrapRepackCommand.Allocation allocation : command.getAllocations()) {
            if (!requestedRecordIds.add(allocation.getRecordId())) {
                throw new IllegalStateException("同一来源记录不能重复分配");
            }
            MesWrapRecordEntity source = wrapRecordMapper.selectOne(
                    new LambdaQueryWrapper<MesWrapRecordEntity>()
                            .eq(MesWrapRecordEntity::getTenantId, TenantContextHolder.getTenantId())
                            .eq(MesWrapRecordEntity::getFactoryCode, factory)
                            .eq(MesWrapRecordEntity::getId, allocation.getRecordId())
                            .last("FOR UPDATE"));
            if (source == null) {
                throw new IllegalStateException("包装内容记录不存在：" + allocation.getRecordId());
            }
            if (!MesWrapRecordStatusEnum.UNPACKED.name().equals(source.getPackingStatus())
                    && !MesWrapRecordStatusEnum.PARTIAL.name().equals(source.getPackingStatus())) {
                throw new IllegalStateException("包装内容不处于可重组状态：" + source.getId());
            }
            BigDecimal available = positive(source.getAvailableQuantity());
            if (allocation.getQuantity().compareTo(available) > 0) {
                throw new IllegalStateException("重组数量超过可用数量，记录：" + source.getId());
            }
            if (template != null && (!same(template.getTaskCode(), source.getTaskCode())
                    || !same(template.getProcedureTaskCode(), source.getProcedureTaskCode())
                    || !same(template.getArrangeCode(), source.getArrangeCode()))) {
                throw new IllegalStateException("不同工单、工序任务或派工单的内容不能混箱");
            }
            template = template == null ? source : template;
            sources.add(source);
            if (StrUtil.isNotBlank(source.getWrapCode())) {
                sourceWrapCodes.add(source.getWrapCode());
            }
            total = total.add(allocation.getQuantity());
        }
        if (template == null || total.signum() <= 0) {
            throw new IllegalStateException("重组数量必须大于零");
        }

        requireIndependentSourceBoxes(factory, sources);
        inboundGuard.requireAvailable(occupied, factory, null, sources);
        requireRepackRelease(factory, sources);
        for (int i = 0; i < sources.size(); i++) {
            checkRepackQuantity(sources.get(i), command.getAllocations().get(i).getQuantity());
        }
        MesWrapEntity target = resolveTarget(command.getTargetWrapCode(), template);
        if (!Objects.equals(target.getFactoryCode(), factory)) {
            throw new IllegalStateException("目标箱码不属于本工厂");
        }
        if (expectedTarget != null) {
            List<MesWrapRecordEntity> targetMembers = packed(factory, target.getWrapCode(), true);
            inboundGuard.requireAvailable(occupied, factory, target.getTaskCode(), targetMembers);
            requireRepackRelease(factory, targetMembers);
        }
        BigDecimal current = positive(target.getCurrentQuantity());
        if (target.getWrapCapacity() == null || target.getWrapCapacity() <= 0) {
            throw new IllegalStateException("目标包装容量无效，不能执行重组");
        }
        if (current.add(total).compareTo(BigDecimal.valueOf(target.getWrapCapacity())) > 0) {
            throw new IllegalStateException("重组后数量超过目标包装容量");
        }
        if (!same(target.getTaskCode(), template.getTaskCode())
                || !same(target.getProcedureTaskCode(), template.getProcedureTaskCode())
                || !same(target.getArrangeCode(), template.getArrangeCode())) {
            throw new IllegalStateException("目标箱码与待重组内容的生产任务不一致");
        }

        for (int i = 0; i < sources.size(); i++) {
            MesWrapRecordEntity source = sources.get(i);
            BigDecimal moved = command.getAllocations().get(i).getQuantity();
            BigDecimal remaining = positive(source.getAvailableQuantity()).subtract(moved);
            source.setAvailableQuantity(remaining);
            source.setPackingStatus(remaining.signum() == 0
                    ? MesWrapRecordStatusEnum.MOVED.name() : MesWrapRecordStatusEnum.PARTIAL.name());
            source.setOperationRequestId(command.getRequestId());
            if (wrapRecordMapper.updateById(source) != 1) {
                throw new IllegalStateException("重组来源可用数量未更新，操作已回滚");
            }

            MesWrapRecordEntity child = new MesWrapRecordEntity()
                    .setReportId(source.getReportId())
                    .setWrapCode(target.getWrapCode())
                    .setTaskCode(source.getTaskCode())
                    .setProcedureTaskCode(source.getProcedureTaskCode())
                    .setArrangeCode(source.getArrangeCode())
                    .setTransferCode(source.getTransferCode())
                    .setQuantity(moved)
                    .setAvailableQuantity(BigDecimal.ZERO)
                    .setPackingStatus(MesWrapRecordStatusEnum.PACKED.name())
                    .setSourceRecordId(source.getId())
                    .setOperationRequestId(command.getRequestId())
                    .setFactoryCode(source.getFactoryCode());
            if (wrapRecordMapper.insert(child) != 1) {
                throw new IllegalStateException("重组后的箱内明细未保存，操作已回滚");
            }
        }

        BigDecimal targetQuantity = current.add(total);
        target.setCurrentQuantity(targetQuantity);
        target.setStatus(targetQuantity.compareTo(BigDecimal.valueOf(target.getWrapCapacity())) == 0
                ? MesWrapStatusEnum.SEALED.name() : MesWrapStatusEnum.OPEN.name());
        target.setSourceMode("REPACK");
        target.setRepackTime(LocalDateTime.now());
        if (!updateById(target)) {
            throw new IllegalStateException("重组目标箱数量未更新，操作已回滚");
        }

        saveOperation(factory, command.getRequestId(), MesWrapOperationTypeEnum.REPACK.name(),
                String.join(",", sourceWrapCodes), target.getWrapCode(), total, command.getReason(), command.getAllocations());
        return target.getWrapCode();
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public MesWrapRepackCommand.Receipt repackReceipt(MesWrapRepackCommand command) {
        String box = lockedRepackReceipt(access.require("write"), command);
        return new MesWrapRepackCommand.Receipt(command.getRequestId(), box != null, box);
    }

    /** 查询与提交按同一租户请求号串行，核实原工厂和原分配；无已提交履历时返回空。 */
    private String lockedRepackReceipt(String factory, MesWrapRepackCommand command) {
        command.setRequestId(command.getRequestId().trim());
        command.setTargetWrapCode(StrUtil.trim(command.getTargetWrapCode()));
        command.setReason(command.getReason().trim());
        command.setAllocations(command.getAllocations().stream()
                .sorted(Comparator.comparing(MesWrapRepackCommand.Allocation::getRecordId))
                .toList());
        lockOperation(command.getRequestId());
        MesWrapOperationEntity existing = findOperation(command.getRequestId(), factory);
        if (existing != null) {
            boolean targetConflict = StrUtil.isNotBlank(command.getTargetWrapCode())
                    && !command.getTargetWrapCode().equals(existing.getTargetWrapCode());
            if (!MesWrapOperationTypeEnum.REPACK.name().equals(existing.getOperationType())
                    || !command.getReason().equals(existing.getReason())
                    || targetConflict
                    || !JSONUtil.toJsonStr(command.getAllocations()).equals(existing.getDetailSnapshot())) {
                throw new IllegalStateException("请求号已用于其他包装操作");
            }
            if (StrUtil.isBlank(existing.getTargetWrapCode())) {
                throw new IllegalStateException("原重组履历缺少目标箱码，请核实原箱");
            }
            return existing.getTargetWrapCode();
        }
        return null;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void registerQuantityPackage(MesWrapEntity wrap, Long reportId, String transferCode, BigDecimal quantity) {
        if (reportId == null || quantity == null || quantity.signum() <= 0) {
            throw new IllegalStateException("包装报工记录和数量不能为空");
        }
        wrap.setWrapCode(StrUtil.trim(wrap.getWrapCode()));
        if (StrUtil.isBlank(wrap.getWrapCode())) {
            throw new IllegalStateException("包装箱码不能为空");
        }
        MesWrapEntity existing = lockWrap(wrap.getWrapCode());
        if (existing != null) {
            throw new IllegalStateException("该箱码已被使用：" + wrap.getWrapCode());
        }
        wrap.setCurrentQuantity(quantity);
        wrap.setStatus(MesWrapStatusEnum.SEALED.name());
        wrap.setSourceMode("PACKAGE_QUANTITY");
        if (wrap.getWrapCapacity() == null) {
            wrap.setWrapCapacity(quantity.setScale(0, java.math.RoundingMode.CEILING).intValueExact());
        }
        if (quantity.compareTo(BigDecimal.valueOf(wrap.getWrapCapacity())) > 0) {
            throw new IllegalStateException("报工数量超过包装容量");
        }
        if (!save(wrap)) {
            throw new IllegalStateException("数量包装主档必要写失败，整笔报工回滚");
        }
        MesWrapRecordEntity record = new MesWrapRecordEntity()
                .setReportId(reportId)
                .setWrapCode(wrap.getWrapCode())
                .setTaskCode(wrap.getTaskCode())
                .setProcedureTaskCode(wrap.getProcedureTaskCode())
                .setArrangeCode(wrap.getArrangeCode())
                .setTransferCode(transferCode)
                .setQuantity(quantity)
                .setAvailableQuantity(BigDecimal.ZERO)
                .setPackingStatus(MesWrapRecordStatusEnum.PACKED.name())
                .setFactoryCode(wrap.getFactoryCode());
        if (wrapRecordMapper.insert(record) != 1) {
            throw new IllegalStateException("数量包装内容必要写失败，整笔报工回滚");
        }
    }

    private void lockOperation(String requestId) {
        if (!Integer.valueOf(1).equals(wrapOperationMapper.lockOperation(TenantContextHolder.getTenantId(), requestId))) {
            throw new IllegalStateException("未取得包装操作原号锁");
        }
    }

    /** 包装身份在租户、工厂内解析；执行命令时锁定这条实际箱档。 */
    private MesWrapEntity productionBox(String code, String factory, boolean lock) {
        var query = new LambdaQueryWrapper<MesWrapEntity>()
                .eq(MesWrapEntity::getTenantId, TenantContextHolder.getTenantId())
                .eq(MesWrapEntity::getFactoryCode, factory)
                .eq(MesWrapEntity::getWrapCode, code);
        if (lock) {
            query.last("FOR UPDATE");
        }
        return baseMapper.selectOne(query);
    }

    private List<MesWrapRecordEntity> packed(String factory, String boxCode, boolean lock) {
        var query = new LambdaQueryWrapper<MesWrapRecordEntity>()
                .eq(MesWrapRecordEntity::getTenantId, TenantContextHolder.getTenantId())
                .eq(MesWrapRecordEntity::getFactoryCode, factory)
                .eq(MesWrapRecordEntity::getWrapCode, boxCode)
                .eq(MesWrapRecordEntity::getPackingStatus, MesWrapRecordStatusEnum.PACKED.name())
                .orderByAsc(MesWrapRecordEntity::getId);
        if (lock) {
            query.last("FOR UPDATE");
        }
        return wrapRecordMapper.selectList(query);
    }

    /** 旧履历缺少工厂时沿操作原箱核归属，不能凭另一个工厂的请求号回放。 */
    private MesWrapOperationEntity findOperation(String requestId, String factory) {
        MesWrapOperationEntity operation = wrapOperationMapper.selectOne(new LambdaQueryWrapper<MesWrapOperationEntity>()
                .eq(MesWrapOperationEntity::getTenantId, TenantContextHolder.getTenantId())
                .eq(MesWrapOperationEntity::getRequestId, requestId));
        if (operation == null) {
            return null;
        }
        String owner = operation.getFactoryCode();
        if (StrUtil.isBlank(owner)) {
            String boxCode = MesWrapOperationTypeEnum.UNPACK.name().equals(operation.getOperationType())
                    ? operation.getSourceWrapCodes() : operation.getTargetWrapCode();
            MesWrapEntity box = baseMapper.selectOne(new LambdaQueryWrapper<MesWrapEntity>()
                    .eq(MesWrapEntity::getTenantId, TenantContextHolder.getTenantId())
                    .eq(MesWrapEntity::getWrapCode, boxCode));
            owner = box == null ? null : box.getFactoryCode();
        }
        if (!Objects.equals(owner, factory)) {
            throw new IllegalStateException("当前工厂无法核实该包装操作原号");
        }
        return operation;
    }

    /**
     * 没有工单号的旧拆出行只能来自同厂独立箱。生产箱的成员缺少来源时须先核实，
     * 否则重组会把仍受原工单入库约束的实物当作独立包装。
     */
    private void requireIndependentSourceBoxes(String factory, List<MesWrapRecordEntity> sources) {
        Set<String> codes = new TreeSet<>();
        for (MesWrapRecordEntity source : sources) {
            if (StrUtil.isBlank(source.getTaskCode())) {
                if (StrUtil.isBlank(source.getWrapCode())) {
                    throw new IllegalStateException("拆出内容缺少原箱码，无法核实独立包装来源");
                }
                codes.add(source.getWrapCode());
            }
        }
        for (String code : codes) {
            MesWrapEntity header = productionBox(code, factory, true);
            if (header == null || StrUtil.isNotBlank(header.getTaskCode())) {
                throw new IllegalStateException("拆出内容缺少来源工单，请核对原箱 " + code);
            }
        }
    }

    private MesWrapEntity lockWrap(String wrapCode) {
        return baseMapper.selectOne(new LambdaQueryWrapper<MesWrapEntity>()
                .eq(MesWrapEntity::getWrapCode, wrapCode)
                .last("FOR UPDATE"));
    }

    private MesWrapEntity resolveTarget(String targetWrapCode, MesWrapRecordEntity template) {
        if (StrUtil.isNotBlank(targetWrapCode)) {
            MesWrapEntity target = productionBox(targetWrapCode, template.getFactoryCode(), true);
            if (target == null) {
                throw new IllegalStateException("目标箱码不存在：" + targetWrapCode);
            }
            if (!MesWrapStatusEnum.OPEN.name().equals(target.getStatus())
                    && !MesWrapStatusEnum.UNPACKED.name().equals(target.getStatus())) {
                throw new IllegalStateException("目标箱码不是可装箱状态");
            }
            return target;
        }
        MesWrapEntity sourceWrap = productionBox(template.getWrapCode(), template.getFactoryCode(), true);
        if (sourceWrap == null || !Objects.equals(sourceWrap.getFactoryCode(), template.getFactoryCode())
                || StrUtil.isBlank(sourceWrap.getRuleCode())) {
            throw new IllegalStateException("来源包装缺少有效包装规则，无法自动生成目标箱码");
        }
        MesWrapEntity target = new MesWrapEntity()
                .setRuleCode(sourceWrap.getRuleCode())
                .setTaskCode(template.getTaskCode())
                .setProcedureTaskCode(template.getProcedureTaskCode())
                .setArrangeCode(template.getArrangeCode())
                .setWrapType(sourceWrap.getWrapType())
                .setSourceMode("REPACK")
                .setFactoryCode(sourceWrap.getFactoryCode());
        addData(target);
        return target;
    }

    private void saveOperation(String factory, String requestId, String operationType, String sourceWrapCodes,
                               String targetWrapCode, BigDecimal quantity, String reason, Object snapshot) {
        MomUser user = SecurityUtils.getUser();
        MesWrapOperationEntity operation = new MesWrapOperationEntity()
                .setFactoryCode(factory)
                .setRequestId(requestId)
                .setOperationType(operationType)
                .setSourceWrapCodes(sourceWrapCodes)
                .setTargetWrapCode(targetWrapCode)
                .setQuantity(quantity)
                .setReason(reason)
                .setDetailSnapshot(JSONUtil.toJsonStr(snapshot))
                .setOperatorCode(user == null ? "SYSTEM" : user.getUsername())
                .setOperatorName(user == null ? "系统" : user.getName())
                .setOperationTime(LocalDateTime.now());
        if (wrapOperationMapper.insert(operation) != 1) {
            throw new IllegalStateException("包装操作履历未保存，操作已回滚");
        }
    }

    /**
     * 保持单件码的实物完整性。只有能追到数量包装原报工的来源可以部分分配；
     * 老箱缺原报工模式时仍可按原可用余额整行转移。
     */
    private void checkRepackQuantity(MesWrapRecordEntity source, BigDecimal moved) {
        if (moved.signum() <= 0) {
            throw new IllegalStateException("重组数量必须大于零");
        }
        if (ReportModeEnum.PACKAGE_ONE_CODE.name().equals(source.getSourceReportMode())) {
            if (BigDecimal.ONE.compareTo(positive(source.getQuantity())) != 0
                    || BigDecimal.ONE.compareTo(positive(source.getAvailableQuantity())) != 0
                    || BigDecimal.ONE.compareTo(moved) != 0) {
                throw new IllegalStateException("单件码只能整件重组，请核对来源：" + source.getTransferCode());
            }
        } else if (!ReportModeEnum.PACKAGE_QUANTITY.name().equals(source.getSourceReportMode())
                && moved.compareTo(source.getAvailableQuantity()) != 0) {
            throw new IllegalStateException("来源未核实为数量包装，仅可整行移入：" + source.getId());
        }
    }

    /** 持有生产工单锁后重读质检余额。向已有箱追加实物时也须核其在箱成员，防止混入退回待判的批次。 */
    private void requireRepackRelease(String factory, List<MesWrapRecordEntity> members) {
        recordService.loadRepackModes(members, factory);
        for (MesWrapRecordEntity member : members) {
            if (member.getRepackHoldReason() != null) {
                throw new CheckedException("包装内容 " + member.getTransferCode() + "：" + member.getRepackHoldReason());
            }
        }
    }

    private BigDecimal positive(BigDecimal quantity) {
        if (quantity != null && quantity.signum() < 0) {
            throw new IllegalStateException("包装数量账存在负数，请先完成数据复核");
        }
        return quantity == null ? BigDecimal.ZERO : quantity;
    }

    private boolean same(String left, String right) {
        return StrUtil.equals(left, right);
    }
}
