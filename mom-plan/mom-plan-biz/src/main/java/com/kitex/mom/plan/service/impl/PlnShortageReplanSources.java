package com.kitex.mom.plan.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.kitex.common.core.entity.SearchPage;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.plan.agent.service.PlanAgentActualScopeAccess;
import com.kitex.mom.plan.dto.PlanShortageLocalReplanDTO.IssueSource;
import com.kitex.mom.plan.dto.PlanShortageLocalReplanDTO.MaterialSource;
import com.kitex.mom.plan.dto.PlanShortageLocalReplanDTO.SupplySource;
import com.kitex.mom.plan.service.PlanMatMrpService;
import com.kitex.mom.plan.entity.PlanMatMrpEntity;
import com.kitex.mom.plan.entity.PlnIssueEntity;
import com.kitex.mom.plan.mapper.PlanMatMrpMapper;
import com.kitex.mom.plan.mapper.PlnIssueMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import com.kitex.mom.mes.api.feign.RemoteMesTaskService;
import com.kitex.mom.mes.dto.MesApsLocalScheduleDTO;
import com.kitex.mom.plan.dto.PlanShortageLocalReplanDTO.BatchChoice;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** 缺料重排的原单选择。按登录组织查询并保留原主键，由正式重排入口再次锁单验算。 */
@Service
@RequiredArgsConstructor
public class PlnShortageReplanSources {

    static final Set<String> SHORTAGES = Set.of("SHORTAGE", "SUBSTITUTE_PENDING", "PARTIAL_SHORTAGE");
    private final PlanMatMrpMapper materials;
    private final PlnIssueMapper issues;
    private final PlanAgentActualScopeAccess access;
    private final PlanMatMrpService mrpService;
    private final PlnShortageBatchScope batchScopes;
    private final RemoteMesTaskService mes;

    /** 分页查仍有缺口的需求行；从 MRP 原行进入时返回其当前状态，包括已齐套。 */
    public IPage<MaterialSource> materials(SearchPage page, String keyword, Long mrpId) {
        var query = materialQuery();
        if (mrpId != null) {
            query.eq(PlanMatMrpEntity::getId, mrpId);
        } else {
            query.in(PlanMatMrpEntity::getReadinessStatus, SHORTAGES)
                    .gt(PlanMatMrpEntity::getRemainingDemandNum, BigDecimal.ZERO);
            if (StrUtil.isNotBlank(keyword)) {
                String term = keyword.trim();
                query.and(q -> q.like(PlanMatMrpEntity::getPlanDemandNo, term)
                        .or().like(PlanMatMrpEntity::getMatCode, term).or().like(PlanMatMrpEntity::getMatName, term));
            }
        }
        var result = materials.selectPage(PlnShortageReplanSources.<PlanMatMrpEntity>page(page),
                query.orderByDesc(PlanMatMrpEntity::getId));
        return result.convert(row -> {
            var remaining = row.getRemainingDemandNum();
            return new MaterialSource(row.getId().toString(), row.getPlanDemandNo(), row.getMatCode(), row.getMatName(),
                    row.getDemandWarehouseCode(), row.getMrpRunNo(), row.getMpsBucketNo(),
                    remaining == null ? null : remaining.toPlainString(),
                    row.getMatUnit(), remaining != null && remaining.signum() > 0 && row.getReadinessStatus() != null
                            && SHORTAGES.contains(row.getReadinessStatus()));
        });
    }

    /** 分页查当前缺料行可选择的根计划，支持按正式单号检索。 */
    public IPage<IssueSource> plans(SearchPage page, Long mrpId, String keyword) {
        var query = planQuery(material(mrpId));
        if (StrUtil.isNotBlank(keyword)) {
            query.like(PlnIssueEntity::getIssueNo, keyword.trim());
        }
        var result = issues.selectPage(PlnShortageReplanSources.<PlnIssueEntity>page(page), query);
        return result.convert(row -> new IssueSource(row.getId().toString(), row.getIssueNo(),
                row.getProductCode(), row.getProductName()));
    }

    /** 预演前展示与发布时同源的齐料依据；建议办理到货对账时不允许按旧缺口延期。 */
    public SupplySource supply(Long mrpId) {
        var line = mrpService.shortageSupplyForReplan(material(mrpId));
        boolean usable = line.getShortageNum() != null && line.getShortageNum().signum() > 0
                && Boolean.TRUE.equals(line.getSupplyEvidenceComplete()) && line.getExpectedSupplyTime() != null
                && !"REFRESH_MRP_RECONCILE".equals(line.getRecommendedActionCode());
        return new SupplySource(mrpId.toString(), line.getPlanDemandId().toString(), line.getExpectedSupplyTime(),
                line.getSupplyTimePrecision(), usable, line.getRecommendedAction());
    }

    /** 执行批选项。用户选中后再读取该批的实际工序。 */
    public record BatchOption(@Schema(description = "执行批主键") String id,
            @Schema(description = "执行批号") String number, @Schema(description = "拆批或合批") String type,
            @Schema(description = "原分配指纹") String fingerprint) {
    }

    /** 计划分配和车间接单共同组成提交前的核对视图。 */
    public record BatchEvidence(@Schema(description = "原分配及所有来源") BatchChoice batch,
            @Schema(description = "MES 实际工序和可移动状态") MesApsLocalScheduleDTO.StateBundle execution) {
    }

    /** 查询选定 MRP 行和来源计划的物理批次，避免对每个兄弟批逐个远程查单。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<BatchOption> batches(Long mrpId, Long issueId) {
        return batchScopes.choices(selectedIssue(mrpId, issueId)).stream()
                .map(row -> new BatchOption(row.getId().toString(), row.getBatchNo(), row.getBatchType(),
                        row.getSourceFingerprint())).toList();
    }

    /** 同一批可以从次来源读取，车间必须能核实完整来源或明确尚未接单。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public BatchEvidence batchEvidence(Long mrpId, Long issueId, Long batchId, String fingerprint) {
        var issue = selectedIssue(mrpId, issueId);
        var scope = batchScopes.resolve(issue, batchId, fingerprint, false);
        var response = mes.shortageBatchStates(issue.getIssueNo(), issue.getFactoryCode(), scope.contract());
        if (response == null || !response.isOk() || response.getData() == null) {
            throw new CheckedException(response == null ? "车间接单暂不可查" : StrUtil.blankToDefault(response.getMsg(), "车间接单核对失败"));
        }
        return new BatchEvidence(scope.choice(), response.getData());
    }

    private PlnIssueEntity selectedIssue(Long mrpId, Long issueId) {
        var issue = issues.selectOne(planQuery(material(mrpId)).eq(PlnIssueEntity::getId, issueId));
        if (issue == null) {
            throw new CheckedException("当前缺料行未关联这张锁定计划");
        }
        return issue;
    }

    private PlanMatMrpEntity material(Long id) {
        var row = materials.selectOne(materialQuery().eq(PlanMatMrpEntity::getId, id));
        if (row == null) {
            throw new CheckedException("当前工厂未找到原 MRP 行");
        }
        return row;
    }

    private LambdaQueryWrapper<PlanMatMrpEntity> materialQuery() {
        String factory = FactoryContextHolder.getFactoryCode();
        access.require(factory, "read");
        return new LambdaQueryWrapper<PlanMatMrpEntity>()
                .eq(PlanMatMrpEntity::getTenantId, TenantContextHolder.getTenantId())
                .eq(PlanMatMrpEntity::getFactoryCode, factory);
    }

    /** 选单和未指定计划的旧调用共享同一范围。MPS 拆量只允许本桶，旧单以来源需求号核对。 */
    static LambdaQueryWrapper<PlnIssueEntity> planQuery(PlanMatMrpEntity mrp) {
        var query = new LambdaQueryWrapper<PlnIssueEntity>()
                .eq(PlnIssueEntity::getTenantId, mrp.getTenantId())
                .eq(PlnIssueEntity::getFactoryCode, mrp.getFactoryCode())
                .isNull(PlnIssueEntity::getSourceMrpId)
                .eq(PlnIssueEntity::getLockStatus, true)
                .isNotNull(PlnIssueEntity::getLockTaskId)
                .notIn(PlnIssueEntity::getStatus, "3", "4")
                .orderByDesc(PlnIssueEntity::getLockTime).orderByDesc(PlnIssueEntity::getId);
        if (mrp.getMpsLineId() != null) {
            return query.eq(PlnIssueEntity::getMpsLineId, mrp.getMpsLineId());
        }
        Consumer<LambdaQueryWrapper<PlnIssueEntity>> legacy = q -> q
                .and(k -> k.isNull(PlnIssueEntity::getPlanningSourceKey)
                        .or().eq(PlnIssueEntity::getPlanningSourceKey, ""))
                .and(d -> d.eq(PlnIssueEntity::getSourceDemandNo, mrp.getPlanDemandNo())
                        .or(old -> old.and(n -> n.isNull(PlnIssueEntity::getSourceDemandNo)
                                        .or().eq(PlnIssueEntity::getSourceDemandNo, ""))
                                .eq(PlnIssueEntity::getIssueNo, mrp.getPlanDemandNo())));
        query.isNull(PlnIssueEntity::getMpsLineId);
        if (StrUtil.isBlank(mrp.getPlanningSourceKey())) {
            return query.and(legacy);
        }
        return query.and(keys -> keys.eq(PlnIssueEntity::getPlanningSourceKey, mrp.getPlanningSourceKey())
                .or(legacy));
    }

    private static <T> Page<T> page(SearchPage request) {
        if (request.getCurrent() < 1 || request.getSize() < 1 || request.getSize() > 100) {
            throw new CheckedException("原单查询页码必须为正数，每页最多 100 行");
        }
        return new Page<>(request.getCurrent(), request.getSize());
    }
}
