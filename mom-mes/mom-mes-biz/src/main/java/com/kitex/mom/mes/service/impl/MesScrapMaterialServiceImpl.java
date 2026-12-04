package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.dto.MesQualityDispositionDTO;
import com.kitex.mom.mes.dto.MesScrapAuditHistoryDTO;
import com.kitex.mom.mes.entity.MesScrapMaterialEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.enums.MesSourceQuantityKind;
import com.kitex.mom.mes.mapper.MesScrapAuditEventMapper.Entry;
import com.kitex.mom.mes.mapper.MesScrapMaterialMapper;
import com.kitex.mom.mes.mapper.MesTaskMapper;
import com.kitex.mom.mes.service.MesApsSourceQuantityService;
import com.kitex.mom.mes.service.MesScrapMaterialService;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 报废品管理服务实现
 *
 * @author system
 * @since 2025-01-27
 */
@Service
@RequiredArgsConstructor
public class MesScrapMaterialServiceImpl extends ServiceImpl<MesScrapMaterialMapper, MesScrapMaterialEntity> implements MesScrapMaterialService {

    private final MesTaskMapper taskMapper;
    private final MesApsSourceQuantityService sourceQuantityService;
    private final MesActualFactoryAccessService access;
    private final MesScrapAuditHistoryService history;

    @Override
    public IPage<MesScrapMaterialEntity> queryPage(Page<MesScrapMaterialEntity> pageParam, MesScrapMaterialEntity query) {
        String factory = access.require("read");
        QueryWrapper<MesScrapMaterialEntity> queryWrapper = new QueryWrapper<>();

        queryWrapper.lambda()
                .eq(MesScrapMaterialEntity::getTenantId, TenantContextHolder.getTenantId())
                .eq(MesScrapMaterialEntity::getFactoryCode, factory)
                .like(StrUtil.isNotBlank(query.getMatCode()), MesScrapMaterialEntity::getMatCode, query.getMatCode())
                .like(StrUtil.isNotBlank(query.getMatName()), MesScrapMaterialEntity::getMatName, query.getMatName())
                .like(StrUtil.isNotBlank(query.getOperator()), MesScrapMaterialEntity::getOperator, query.getOperator())
                .like(StrUtil.isNotBlank(query.getWorkOrder()), MesScrapMaterialEntity::getWorkOrder, query.getWorkOrder())
                .like(StrUtil.isNotBlank(query.getApsBatchNo()), MesScrapMaterialEntity::getApsBatchNo, query.getApsBatchNo())
                .eq(StrUtil.isNotBlank(query.getShift()), MesScrapMaterialEntity::getShift, query.getShift())
                .eq(StrUtil.isNotBlank(query.getMaterialType()), MesScrapMaterialEntity::getMaterialType, query.getMaterialType())
                .eq(StrUtil.isNotBlank(query.getSourceType()), MesScrapMaterialEntity::getSourceType, query.getSourceType())
                .eq(StrUtil.isNotBlank(query.getStatus()), MesScrapMaterialEntity::getStatus, query.getStatus())
                .orderByDesc(MesScrapMaterialEntity::getCreateTime);

        return this.page(pageParam, queryWrapper);
    }

    @Override
    public MesScrapMaterialEntity read(Long id) {
        return find(id, access.require("read"), false);
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public MesScrapAuditHistoryDTO.View auditHistory(Long id) {
        return history.view(read(id));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void create(MesScrapMaterialEntity entity) {
        String factory = access.require("write");
        validateDraft(entity);
        String requestId = StrUtil.blankToDefault(StrUtil.trim(entity.getRequestId()), UUID.randomUUID().toString());
        if (requestId.length() > 64) throw new CheckedException("报废记录幂等号不能超过64位");
        String fingerprint = fingerprint(entity);
        baseMapper.lockRequest("MES_SCRAP:" + requestId);
        MesScrapMaterialEntity existing = this.getOne(scope(factory)
                .eq(MesScrapMaterialEntity::getRequestId, requestId), false);
        if (existing != null) {
            if (!Objects.equals(existing.getRequestFingerprint(), fingerprint)) {
                throw new CheckedException("报废记录幂等号已使用且载荷不一致");
            }
            return;
        }
        bindSourceTask(entity, factory);
        entity.setId(null);
        entity.setTenantId(TenantContextHolder.getTenantId());
        entity.setFactoryCode(factory);
        entity.setDelFlag("0");
        entity.setCreateBy(null);
        entity.setCreateTime(null);
        entity.setUpdateBy(null);
        entity.setUpdateTime(null);
        entity.setRequestId(requestId).setRequestFingerprint(fingerprint)
                .setSourceType("MANUAL").setSourceReference(null)
                .setStatus("0").setAuditVersion(0).setAuditor(null).setAuditTime(null);
        if (!this.save(entity)) throw new CheckedException("报废记录保存失败");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void edit(MesScrapMaterialEntity entity) {
        String factory = access.require("write");
        validateDraft(entity);
        MesScrapMaterialEntity current = find(entity.getId(), factory, true);
        if (!"0".equals(current.getStatus())) {
            throw new CheckedException("已审核报废记录请先撤审，再修改单据");
        }
        bindSourceTask(entity, factory);
        // 可编辑字段白名单。允许清空非必填值，保留原组织、请求身份、审核轮次和来源类型。
        var update = updateScope(current)
                .set(MesScrapMaterialEntity::getUpdateBy, SecurityUtils.getUser().getUsername())
                .set(MesScrapMaterialEntity::getUpdateTime, MesScrapAuditHistoryService.now())
                .set(MesScrapMaterialEntity::getMatCode, entity.getMatCode())
                .set(MesScrapMaterialEntity::getMatName, entity.getMatName())
                .set(MesScrapMaterialEntity::getMatSpec, entity.getMatSpec())
                .set(MesScrapMaterialEntity::getQuantity, entity.getQuantity())
                .set(MesScrapMaterialEntity::getOperator, entity.getOperator())
                .set(MesScrapMaterialEntity::getWorkOrder, entity.getWorkOrder())
                .set(MesScrapMaterialEntity::getSourceTaskId, entity.getSourceTaskId())
                .set(MesScrapMaterialEntity::getApsBatchNo, entity.getApsBatchNo())
                .set(MesScrapMaterialEntity::getScrapTime, entity.getScrapTime())
                .set(MesScrapMaterialEntity::getShift, entity.getShift())
                .set(MesScrapMaterialEntity::getMaterialType, entity.getMaterialType())
                .set(MesScrapMaterialEntity::getScrapType, entity.getScrapType())
                .set(MesScrapMaterialEntity::getUnit, entity.getUnit())
                .set(MesScrapMaterialEntity::getScrapReason, entity.getScrapReason())
                .set(MesScrapMaterialEntity::getScrapLocation, entity.getScrapLocation())
                .set(MesScrapMaterialEntity::getRemark, entity.getRemark())
                .set(MesScrapMaterialEntity::getRequestFingerprint, fingerprint(entity));
        updateOne(update, "报废记录更新失败");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deletePending(List<Long> ids) {
        String factory = access.require("write");
        if (ids == null || ids.isEmpty()) {
            return;
        }
        List<MesScrapMaterialEntity> rows = baseMapper.selectList(scope(factory)
                .in(MesScrapMaterialEntity::getId, ids).orderByAsc(MesScrapMaterialEntity::getId)
                .last("FOR UPDATE"));
        if (rows.size() != ids.stream().distinct().count()) throw new CheckedException("部分报废记录不存在");
        if (rows.stream().anyMatch(item -> !"0".equals(item.getStatus()))) {
            throw new CheckedException("已审核报废记录不能删除，请先撤销审核");
        }
        if (baseMapper.delete(scope(factory).in(MesScrapMaterialEntity::getId, ids)) != rows.size()) {
            throw new CheckedException("报废记录删除失败");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void createFromQualityDisposition(MesQualityDispositionDTO command) {
        if (command == null || !"SCRAP".equals(command.getDispositionKind())
                || StrUtil.isBlank(command.getRequestId()) || StrUtil.isBlank(command.getSourceTaskCode())
                || StrUtil.isBlank(command.getFactoryCode())
                || StrUtil.isBlank(command.getMatCode()) || command.getQuantity() == null
                || command.getQuantity().signum() <= 0 || StrUtil.isBlank(command.getReason())) {
            throw new CheckedException("QMS报废同步必须包含请求号、原工单、物料、正数数量和原因");
        }
        String requestId = command.getRequestId().trim();
        if (requestId.length() > 64) throw new CheckedException("QMS报废同步请求号不能超过64位");
        String fingerprint = qualityFingerprint(command);
        baseMapper.lockRequest("MES_SCRAP:" + requestId);
        MesScrapMaterialEntity existing = this.getOne(new LambdaQueryWrapper<MesScrapMaterialEntity>()
                .eq(MesScrapMaterialEntity::getRequestId, requestId), false);
        if (existing != null) {
            if (!Objects.equals(existing.getRequestFingerprint(), fingerprint)) {
                throw new CheckedException("QMS报废同步请求号已使用且载荷不一致");
            }
            return;
        }
        MesTaskEntity task = taskMapper.selectOne(new LambdaQueryWrapper<MesTaskEntity>()
                .eq(MesTaskEntity::getCode, command.getSourceTaskCode().trim())
                .eq(MesTaskEntity::getFactoryCode, command.getFactoryCode().trim()));
        if (task == null) throw new CheckedException("QMS报废同步的原生产工单不存在");
        if (!Objects.equals(task.getMatCode(), command.getMatCode())) {
            throw new CheckedException("QMS报废物料与原生产工单产品不一致");
        }
        MesTaskEntity quantitySourceTask = task;
        if ("REWORK".equals(task.getResourceType()) && StrUtil.isNotBlank(task.getSourceTaskCode())) {
            quantitySourceTask = taskMapper.selectOne(new LambdaQueryWrapper<MesTaskEntity>()
                    .eq(MesTaskEntity::getCode, task.getSourceTaskCode()));
            if (quantitySourceTask == null || !Objects.equals(task.getFactoryCode(), quantitySourceTask.getFactoryCode())
                    || !Objects.equals(task.getMatCode(), quantitySourceTask.getMatCode())) {
                throw new CheckedException("返工报废无法解析同工厂、同产品的原生产工单");
            }
        }
        taskMapper.acquireApsBatchTransactionLock("SCRAP_QUANTITY:" + task.getCode());
        BigDecimal approved = approvedScrap(task);
        if (task.getNoticeNum() == null || approved.add(command.getQuantity()).compareTo(task.getNoticeNum()) > 0) {
            throw new CheckedException("QMS报废后工单累计审批报废数量超过工单数量");
        }
        String sourceType = "QMS_" + StrUtil.blankToDefault(command.getInspectionType(), "PRODUCTION")
                .trim().toUpperCase();
        MesScrapMaterialEntity entity = new MesScrapMaterialEntity()
                .setRequestId(requestId).setRequestFingerprint(fingerprint)
                .setMatCode(command.getMatCode()).setMatName(command.getMatName()).setMatSpec(command.getMatSpec())
                .setQuantity(command.getQuantity()).setOperator(StrUtil.blankToDefault(command.getOperatorName(), "QMS"))
                .setWorkOrder(task.getCode()).setScrapTime(Objects.requireNonNullElse(command.getOccurredTime(), LocalDateTime.now()))
                .setMaterialType("制程报废").setScrapType("QMS_SMASH").setScrapReason(command.getReason().trim())
                .setStatus("1").setAuditor(StrUtil.blankToDefault(command.getOperatorCode(), "QMS"))
                .setAuditTime(LocalDateTime.now()).setAuditVersion(1).setSourceTaskId(task.getId())
                .setApsBatchNo(task.getApsBatchNo()).setSourceType(sourceType)
                .setSourceReference(command.getInspectionTaskId() + ":" + command.getHandleRecordId())
                .setFactoryCode(task.getFactoryCode());
        if (!this.save(entity)) throw new CheckedException("QMS报废同步落账失败");
        if (quantitySourceTask.getPlanNo() != null || quantitySourceTask.getApsBatchNo() != null) {
            sourceQuantityService.record(quantitySourceTask, requestId, MesSourceQuantityKind.SCRAP, command.getQuantity(),
                    entity.getSourceReference(), "QMS【" + command.getInspectionType() + "】报废处置【"
                            + command.getHandleRecordId() + "】，数量【" + command.getQuantity() + "】，原因【"
                            + command.getReason() + "】；执行工单【" + task.getCode() + "】");
        }
    }

    @Override
    public void export(MesScrapMaterialEntity query, HttpServletResponse response) {
//        try {
//
//            // 添加额外的查询条件
//            queryWrapper.lambda()
//                    .like(StrUtil.isNotBlank(query.getMatCode()), MesScrapMaterialEntity::getMatCode, query.getMatCode())
//                    .like(StrUtil.isNotBlank(query.getMatName()), MesScrapMaterialEntity::getMatName, query.getMatName())
//                    .like(StrUtil.isNotBlank(query.getScrapCode()), MesScrapMaterialEntity::getScrapCode, query.getScrapCode())
//                    .like(StrUtil.isNotBlank(query.getScrapName()), MesScrapMaterialEntity::getScrapName, query.getScrapName())
//                    .like(StrUtil.isNotBlank(query.getOperator()), MesScrapMaterialEntity::getOperator, query.getOperator())
//                    .like(StrUtil.isNotBlank(query.getWorkOrder()), MesScrapMaterialEntity::getWorkOrder, query.getWorkOrder())
//                    .eq(StrUtil.isNotBlank(query.getShift()), MesScrapMaterialEntity::getShift, query.getShift())
//                    .eq(StrUtil.isNotBlank(query.getMaterialType()), MesScrapMaterialEntity::getMaterialType, query.getMaterialType())
//                    .eq(StrUtil.isNotBlank(query.getStatus()), MesScrapMaterialEntity::getStatus, query.getStatus())
//                    .orderByDesc(MesScrapMaterialEntity::getCreateTime);
//
//
//            List<MesScrapMaterial> list = this.list(queryWrapper);
//
//            ExcelUtil.exportExcel(list, MesScrapMaterial.class, "报废品管理", response);
//        } catch (Exception e) {
//            throw new CheckedException("导出失败：" + e.getMessage());
//        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public String importData(MultipartFile file) {
//        try {
//            List<MesScrapMaterial> list = ExcelUtil.importExcel(file.getInputStream(), MesScrapMaterial.class);
//
//            if (CollUtil.isEmpty(list)) {
//                throw new CheckedException("导入数据为空");
//            }
//
//            // 数据校验和处理
//            for (MesScrapMaterial item : list) {
//                // 设置默认值
//                if (item.getScrapTime() == null) {
//                    item.setScrapTime(LocalDateTime.now());
//                }
//                if (StrUtil.isBlank(item.getStatus())) {
//                    item.setStatus("0"); // 默认为待审核
//                }
//                if (item.getOrgId() == null) {
//                    item.setOrgId(SecurityUtils.getUser().getOrgId());
//                }
//            }
//
//            this.saveBatch(list);
//
//            return "导入成功，共导入" + list.size() + "条数据";
//        } catch (Exception e) {
//            throw new CheckedException("导入失败：" + e.getMessage());
//        }
        return null;
    }

    @Override
    public void template(HttpServletResponse response) {
//        try {
//            ExcelUtil.exportTemplate(MesScrapMaterial.class, "报废品管理导入模板", response);
//        } catch (Exception e) {
//            throw new CheckedException("模板下载失败：" + e.getMessage());
//        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void audit(Long id, Integer expectedVersion) {
        String factory = access.require("write");
        MesScrapMaterialEntity entity = find(id, factory, true);
        int previous = Objects.requireNonNullElse(entity.getAuditVersion(), 0);
        if ("1".equals(entity.getStatus())) {
            if (expectedVersion != null && (previous < 1 || expectedVersion != previous - 1)) {
                throw new CheckedException("原审核轮次已变化，请重新读取报废单");
            }
            return;
        }
        requireVersion(expectedVersion, previous);
        if (!"0".equals(entity.getStatus()) || previous == Integer.MAX_VALUE) {
            throw new CheckedException("原报废单状态或审核轮次异常");
        }
        validateDraft(entity);
        MesTaskEntity task = bindOriginalTask(entity, factory);
        LocalDateTime occurredAt = MesScrapAuditHistoryService.now();
        int auditVersion = previous + 1;
        var event = MesScrapAuditHistoryService.applies(entity)
                ? prepareApproval(entity, task, auditVersion, occurredAt) : null;
        if (task != null) {
            taskMapper.acquireApsBatchTransactionLock("SCRAP_QUANTITY:" + task.getCode());
            BigDecimal approved = approvedScrap(task);
            if (task.getNoticeNum() == null || approved.add(entity.getQuantity()).compareTo(task.getNoticeNum()) > 0) {
                throw new CheckedException("该工单累计审批报废数量超过工单数量");
            }
            if (task.getPlanNo() != null || task.getApsBatchNo() != null) {
                sourceQuantityService.record(task, "SCRAP-AUDIT:" + id + ":" + auditVersion,
                        MesSourceQuantityKind.SCRAP, entity.getQuantity(), String.valueOf(id),
                        "制程报废记录【" + id + "】审批通过，数量【" + entity.getQuantity() + "】，原因【"
                                + entity.getScrapReason() + "】");
            }
        }
        String reviewer = SecurityUtils.getUser().getUsername();
        var update = updateScope(entity)
                .set(MesScrapMaterialEntity::getStatus, "1")
                .set(MesScrapMaterialEntity::getAuditVersion, auditVersion)
                .set(MesScrapMaterialEntity::getAuditor, reviewer)
                .set(MesScrapMaterialEntity::getAuditTime, occurredAt)
                .set(MesScrapMaterialEntity::getUpdateBy, reviewer)
                .set(MesScrapMaterialEntity::getUpdateTime, occurredAt)
                .set(MesScrapMaterialEntity::getSourceTaskId, entity.getSourceTaskId())
                .set(MesScrapMaterialEntity::getWorkOrder, entity.getWorkOrder())
                .set(MesScrapMaterialEntity::getApsBatchNo, entity.getApsBatchNo())
                .set(MesScrapMaterialEntity::getUnit, entity.getUnit());
        updateOne(update, "报废原单审核状态保存失败");
        history.append(event);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void cancelAudit(Long id, Integer expectedVersion) {
        String factory = access.require("write");
        MesScrapMaterialEntity entity = find(id, factory, true);
        int auditVersion = Objects.requireNonNullElse(entity.getAuditVersion(), 0);
        requireVersion(expectedVersion, auditVersion);
        if ("0".equals(entity.getStatus())) {
            if (auditVersion > 0) {
                return;
            }
            throw new CheckedException("该记录尚未审核");
        }
        if (!"1".equals(entity.getStatus())) {
            throw new CheckedException("原报废单状态异常");
        }
        if (StrUtil.startWithIgnoreCase(entity.getSourceType(), "QMS_")) {
            throw new CheckedException("请从 QMS 原单办理报废纠正");
        }
        MesTaskEntity task = bindOriginalTask(entity, factory);
        LocalDateTime occurredAt = MesScrapAuditHistoryService.now();
        var event = MesScrapAuditHistoryService.applies(entity) ? prepareWithdrawal(entity, occurredAt) : null;
        if (task != null) {
            taskMapper.acquireApsBatchTransactionLock("SCRAP_QUANTITY:" + task.getCode());
            if (task.getPlanNo() != null || task.getApsBatchNo() != null) {
                sourceQuantityService.record(task, "SCRAP-CANCEL:" + id + ":" + auditVersion,
                        MesSourceQuantityKind.SCRAP, entity.getQuantity().negate(), String.valueOf(id),
                        "制程报废记录【" + id + "】撤销第【" + auditVersion + "】次审批，冲回数量【"
                                + entity.getQuantity() + "】");
            }
        }
        var update = updateScope(entity)
                .set(MesScrapMaterialEntity::getStatus, "0")
                .set(MesScrapMaterialEntity::getAuditor, null)
                .set(MesScrapMaterialEntity::getAuditTime, null)
                .set(MesScrapMaterialEntity::getUpdateBy, SecurityUtils.getUser().getUsername())
                .set(MesScrapMaterialEntity::getUpdateTime, occurredAt);
        updateOne(update, "报废原单撤审状态保存失败");
        history.append(event);
    }

    private Entry prepareApproval(
            MesScrapMaterialEntity entity, MesTaskEntity task, int version, LocalDateTime occurredAt) {
        history.requireInstalled();
        return history.approval(entity, task, version, occurredAt);
    }

    private Entry prepareWithdrawal(
            MesScrapMaterialEntity entity, LocalDateTime occurredAt) {
        history.requireInstalled();
        return history.withdrawal(entity, occurredAt);
    }

    /** 读取实际租户工厂的原单，写入时锁定该单，避免审核与修改、撤审并发换版。 */
    private MesScrapMaterialEntity find(Long id, String factory, boolean lock) {
        if (id == null || id <= 0) {
            throw new CheckedException("请选择有效的原报废单");
        }
        var query = scope(factory).eq(MesScrapMaterialEntity::getId, id);
        if (lock) {
            query.last("FOR UPDATE");
        }
        MesScrapMaterialEntity entity = baseMapper.selectOne(query);
        if (entity == null) {
            throw new CheckedException("当前工厂未找到原报废单");
        }
        return entity;
    }

    private LambdaQueryWrapper<MesScrapMaterialEntity> scope(String factory) {
        return new LambdaQueryWrapper<MesScrapMaterialEntity>()
                .eq(MesScrapMaterialEntity::getTenantId, TenantContextHolder.getTenantId())
                .eq(MesScrapMaterialEntity::getFactoryCode, factory);
    }

    private LambdaUpdateWrapper<MesScrapMaterialEntity> updateScope(MesScrapMaterialEntity row) {
        return new LambdaUpdateWrapper<MesScrapMaterialEntity>()
                .eq(MesScrapMaterialEntity::getTenantId, row.getTenantId())
                .eq(MesScrapMaterialEntity::getFactoryCode, row.getFactoryCode())
                .eq(MesScrapMaterialEntity::getId, row.getId())
                .eq(MesScrapMaterialEntity::getStatus, row.getStatus());
    }

    private void updateOne(LambdaUpdateWrapper<MesScrapMaterialEntity> update, String issue) {
        if (baseMapper.update(null, update) != 1) {
            throw new CheckedException(issue);
        }
    }

    private void requireVersion(Integer expected, int actual) {
        if (expected != null && expected != actual) {
            throw new CheckedException("原审核轮次已变化，请重新读取报废单");
        }
    }

    private void validateDraft(MesScrapMaterialEntity entity) {
        if (entity == null || StrUtil.isBlank(entity.getMatCode()) || entity.getQuantity() == null
                || entity.getQuantity().signum() <= 0 || StrUtil.isBlank(entity.getMaterialType())
                || StrUtil.isBlank(entity.getScrapType()) || StrUtil.isBlank(entity.getScrapReason())
                || entity.getScrapTime() == null) {
            throw new CheckedException("请填写报废物料、正数数量、申报时间、物料类型、废品类型和报废原因");
        }
        BigDecimal quantity = entity.getQuantity().stripTrailingZeros();
        if (quantity.scale() > 8 || quantity.precision() - quantity.scale() > 12) {
            throw new CheckedException("报废数量最多 12 位整数和 8 位小数");
        }
        if (!List.of("原料报废", "制程报废").contains(entity.getMaterialType())) {
            throw new CheckedException("物料类型仅支持原料报废或制程报废");
        }
        if ("制程报废".equals(entity.getMaterialType()) && StrUtil.isBlank(entity.getWorkOrder())) {
            throw new CheckedException("制程报废必须关联生产工单");
        }
    }

    private MesTaskEntity bindSourceTask(MesScrapMaterialEntity entity, String factory) {
        if (!"制程报废".equals(entity.getMaterialType())) {
            entity.setSourceTaskId(null).setApsBatchNo(null);
            return null;
        }
        var matches = taskMapper.selectList(new LambdaQueryWrapper<MesTaskEntity>()
                .eq(MesTaskEntity::getTenantId, TenantContextHolder.getTenantId())
                .eq(MesTaskEntity::getFactoryCode, factory)
                .eq(MesTaskEntity::getCode, StrUtil.trim(entity.getWorkOrder())).last("LIMIT 2"));
        if (matches.size() != 1) {
            throw new CheckedException("制程报废须关联当前工厂的唯一生产工单");
        }
        MesTaskEntity task = matches.get(0);
        if (!Objects.equals(task.getMatCode(), entity.getMatCode())) {
            throw new CheckedException("报废物料与生产工单产品不一致");
        }
        entity.setWorkOrder(task.getCode()).setSourceTaskId(task.getId()).setApsBatchNo(task.getApsBatchNo());
        return task;
    }

    /** 审核与撤审继承原工单身份，不能用后来同编码的工单替代。 */
    private MesTaskEntity bindOriginalTask(MesScrapMaterialEntity entity, String factory) {
        Long originalId = entity.getSourceTaskId();
        MesTaskEntity task = bindSourceTask(entity, factory);
        if (task != null && originalId != null && !Objects.equals(originalId, task.getId())) {
            throw new CheckedException("制程报废单的原生产工单已不一致");
        }
        return task;
    }

    private BigDecimal approvedScrap(MesTaskEntity task) {
        return this.list(scope(task.getFactoryCode())
                        .eq(MesScrapMaterialEntity::getSourceTaskId, task.getId())
                        .eq(MesScrapMaterialEntity::getStatus, "1"))
                .stream().map(MesScrapMaterialEntity::getQuantity).filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private String fingerprint(MesScrapMaterialEntity entity) {
        try {
            String raw = String.join("|", String.valueOf(entity.getMatCode()), String.valueOf(entity.getQuantity()),
                    String.valueOf(entity.getWorkOrder()), String.valueOf(entity.getMaterialType()),
                    String.valueOf(entity.getScrapType()), String.valueOf(entity.getScrapReason()),
                    String.valueOf(entity.getScrapLocation()), String.valueOf(entity.getScrapTime()));
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new CheckedException("报废记录指纹生成失败");
        }
    }

    private String qualityFingerprint(MesQualityDispositionDTO command) {
        try {
            String raw = String.join("|", command.getDispositionKind(), String.valueOf(command.getInspectionType()),
                    String.valueOf(command.getInspectionTaskId()), String.valueOf(command.getHandleRecordId()),
                    command.getSourceTaskCode().trim(), command.getMatCode(),
                    command.getQuantity().stripTrailingZeros().toPlainString(), command.getReason().trim());
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new CheckedException("QMS报废同步指纹生成失败");
        }
    }
}
