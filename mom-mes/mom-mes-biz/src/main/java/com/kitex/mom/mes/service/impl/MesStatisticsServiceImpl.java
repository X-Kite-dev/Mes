package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.support.SFunction;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mdm.dto.MdmRouteEngineeringDTO;
import com.kitex.mom.mes.dto.MesOrderVO;
import com.kitex.mom.mes.dto.MesTaskProcessVO;
import com.kitex.mom.mes.dto.ProcessDefectRateDTO;
import com.kitex.mom.mes.dto.WorkOrderStatisticsDTO;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.enums.MesProduceTaskStatusEnum;
import com.kitex.mom.mes.enums.MesTaskStatusEnum;
import com.kitex.mom.mes.mapper.MesProduceTaskMapper;
import com.kitex.mom.mes.mapper.MesProduceTaskMapper.DefectBasis;
import com.kitex.mom.mes.service.MesProduceTaskService;
import com.kitex.mom.mes.service.MesStatisticsRange;
import com.kitex.mom.mes.service.MesStatisticsService;
import com.kitex.mom.mes.service.MesTaskService;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 生产看板
 *
 * @author kitex
 * @since 2025-04-07
 */
@Service
@AllArgsConstructor
public class MesStatisticsServiceImpl implements MesStatisticsService {

    private static final ObjectMapper ENGINEERING_JSON = new ObjectMapper();

    private final MesTaskService taskService;
    private final MesProduceTaskService produceTaskService;
    private final MesProduceTaskMapper produceTaskMapper;

    /**
     * 出货订单数据
     *
     * @return
     */
    @Override
    public List<MesOrderVO> getOrderList(String startTime, String endTime) {
        List<MesOrderVO> resultList = new ArrayList<>();

        return resultList;
    }

    /** {@inheritDoc} */
    @Override
    public List<WorkOrderStatisticsDTO> getWorkOrderStatistics(MesStatisticsRange range) {
        // 到期工单队列的当前执行状态；无计划结束时间不归入任何日期，不回退到建单日。
        List<MesTaskEntity> tasks = taskService.list(timeFilter(MesTaskEntity::getPlanEndDate, range)
                .select(MesTaskEntity::getPlanEndDate, MesTaskEntity::getStatus, MesTaskEntity::getFinishTime));
        Map<LocalDate, List<MesTaskEntity>> tasksByDate = tasks.stream()
                .collect(Collectors.groupingBy(task -> task.getPlanEndDate().toLocalDate()));
        LocalDateTime observedAt = LocalDateTime.now();
        List<WorkOrderStatisticsDTO> result = new ArrayList<>();
        LocalDate lastDate = range.lastDate();
        for (LocalDate date = range.start().toLocalDate(); !date.isAfter(lastDate); date = date.plusDays(1)) {
            List<MesTaskEntity> dayTasks = tasksByDate.getOrDefault(date, Collections.emptyList());
            WorkOrderStatisticsDTO dto = new WorkOrderStatisticsDTO();
            dto.setStatisticsDate(date);
            dto.setDateStr(date.format(DateTimeFormatter.ofPattern("MM-dd")));
            dto.setTotalCount((long) dayTasks.size());
            long completed = 0, inProgress = 0, notStarted = 0, closed = 0, unknown = 0;
            long onTime = 0, delayed = 0, missingFinish = 0, overdue = 0, eligible = 0;
            for (MesTaskEntity task : dayTasks) {
                String status = task.getStatus();
                boolean closedTask = MesTaskStatusEnum.CLOSE.name().equals(status);
                if (closedTask) {
                    closed++;
                }
                // CLOSE也用于未开工撤回和任意关闭；只有真实完工时间能证明关闭前曾完成。
                boolean finished = MesTaskStatusEnum.FINISH.name().equals(status)
                        || (closedTask && task.getFinishTime() != null);
                if (finished) {
                    completed++;
                    eligible++;
                    if (task.getFinishTime() == null) {
                        missingFinish++;
                    } else if (!task.getFinishTime().isAfter(task.getPlanEndDate())) {
                        onTime++;
                    } else {
                        delayed++;
                    }
                } else if (MesTaskStatusEnum.PRODUCT.name().equals(status)) {
                    inProgress++;
                    eligible++;
                    if (task.getPlanEndDate().isBefore(observedAt)) {
                        overdue++;
                    }
                } else if (Set.of(MesTaskStatusEnum.CREATE.name(), MesTaskStatusEnum.ISSUE.name(),
                        MesTaskStatusEnum.DISPATCH.name()).contains(Objects.toString(status, ""))) {
                    notStarted++;
                    eligible++;
                    if (task.getPlanEndDate().isBefore(observedAt)) {
                        overdue++;
                    }
                } else if (!closedTask) {
                    unknown++;
                }
            }
            dto.setCompletedCount(completed);
            dto.setInProgressCount(inProgress);
            dto.setNotStartedCount(notStarted);
            // 工单没有PAUSE/CANCEL状态，不能用派工状态或关闭状态冒充。
            dto.setPausedCount(0L);
            dto.setCancelledCount(0L);
            dto.setClosedCount(closed);
            dto.setUnknownStatusCount(unknown);
            dto.setEligibleCount(eligible);
            dto.setUnknownCompletionTimeCount(missingFinish);
            dto.setOverdueUnfinishedCount(overdue);
            dto.setOnTimeCompletedCount(onTime);
            dto.setDelayedCompletedCount(delayed);
            dto.setCompletionRate(eligible == 0 ? 0.0 : completed * 100.0 / eligible);
            dto.setOnTimeCompletionRate(eligible == 0 ? 0.0 : onTime * 100.0 / eligible);
            result.add(dto);
            if (date.equals(lastDate)) {
                break;
            }
        }
        return result;
    }

	/** {@inheritDoc} */
	@Override
	public List<ProcessDefectRateDTO> getProcessDefectRateRanking(MesStatisticsRange range, Integer limit) {
		Long tenant = TenantContextHolder.getTenantId();
		String factory = FactoryContextHolder.getFactoryCode();
		var tasks = produceTaskMapper.selectDefectBasis(tenant, factory, range.start(), range.end(), range.endExclusive());
		var bundles = new HashMap<Long, Optional<JsonNode>>();
		Map<DefectGroup, List<DefectBasis>> groups = tasks.stream()
				.collect(Collectors.groupingBy(task -> new DefectGroup(task.routeCode(), task.sourceRouteNodeCode(),
						task.matCode(), defectUnit(task, tenant, factory, bundles))));
		var result = new ArrayList<ProcessDefectRateDTO>(groups.size());
		groups.forEach((group, rows) -> result.add(defectRank(group, rows)));
		var byCode = Comparator.nullsLast(Comparator.<String>naturalOrder());
		result.sort(Comparator.comparing(ProcessDefectRateDTO::getDefectRate, Comparator.nullsLast(Comparator.reverseOrder()))
				.thenComparing(ProcessDefectRateDTO::getProcessCode, byCode)
				.thenComparing(ProcessDefectRateDTO::getRouteNodeCode, byCode)
				.thenComparing(ProcessDefectRateDTO::getMaterialCode, byCode)
				.thenComparing(ProcessDefectRateDTO::getReportUnit, byCode));
		long scopePending = result.stream().mapToLong(ProcessDefectRateDTO::getPendingTaskCount).sum();
		int ranking = 0;
		for (var group : result) {
			group.setScopePendingTaskCount(scopePending);
			if (group.getDefectRate() != null) {
				group.setRanking(++ranking);
			}
		}
		if (limit != null && limit > 0 && result.size() > limit) {
			return result.subList(0, limit);
		}
		return result;
	}

	/** 只沿原工程和实际报工核单位。历史主数据调整、重复节点或缺少报工原件时不推断。 */
	private String defectUnit(DefectBasis task, Long tenant, String factory, Map<Long, Optional<JsonNode>> bundles) {
		if (task.orderId() == null || task.sourceRouteNodeCode() == null || task.routeCode() == null
				|| task.matCode() == null || tenant == null || factory == null) {
			return null;
		}
		var bundle = bundles.computeIfAbsent(task.orderId(), id -> originalDefectBundle(task)).orElse(null);
		if (bundle == null || !MdmRouteEngineeringDTO.SCHEMA_VERSION.equals(bundle.path("schemaVersion").textValue())
				|| !tenant.toString().equals(bundle.path("tenantId").textValue())
				|| !factory.equals(bundle.path("factoryCode").textValue())
				|| !task.matCode().equals(bundle.path("bom").path("productCode").textValue())) {
			return null;
		}
		String unit = bundle.path("bom").path("unit").textValue();
		var nodes = bundle.path("graph").path("procedureList");
		if (unit == null || unit.isBlank() || !unit.equals(unit.strip()) || !nodes.isArray()
				|| (task.hasReports() && !unit.equals(task.observedUnit()))
				|| (!task.hasReports() && (!knownDefectQuantity(task)
						|| task.completeNum().signum() != 0 || task.unPassNum().signum() != 0))) {
			return null;
		}
		JsonNode match = null;
		for (var node : nodes) {
			if (task.sourceRouteNodeCode().equals(node.path("routeNodeCode").textValue())) {
				if (match != null) {
					return null;
				}
				match = node;
			}
		}
		return match != null && task.routeCode().equals(match.path("processCode").textValue()) ? unit : null;
	}

	/** 旧单的工程原文或指纹缺失时保留待核，不影响其他工单。 */
	private Optional<JsonNode> originalDefectBundle(DefectBasis task) {
		if (task.bundle() == null || !Objects.equals(task.contentHash(), MesFieldIdentityProofVerifier.sha256(task.bundle()))) {
			return Optional.empty();
		}
		try {
			return Optional.ofNullable(ENGINEERING_JSON.readTree(task.bundle()));
		} catch (JsonProcessingException invalid) {
			return Optional.empty();
		}
	}

	/** 按工序、原节点、物料和原单位聚合，组内数量缺证时不计算部分样本的率。 */
	private ProcessDefectRateDTO defectRank(DefectGroup group, List<DefectBasis> rows) {
		var dto = new ProcessDefectRateDTO();
		dto.setProcessCode(group.processCode());
		dto.setRouteNodeCode(group.nodeCode());
		dto.setMaterialCode(group.materialCode());
		dto.setReportUnit(group.unit());
		dto.setProcessName(rows.stream().map(DefectBasis::routeName).filter(Objects::nonNull).min(String::compareTo).orElse(null));
		dto.setProcessDescription(Objects.toString(dto.getProcessName(), group.processCode()));
		dto.setPendingTaskCount(group.unit() == null ? rows.size() : rows.stream().filter(row -> !knownDefectQuantity(row)).count());
		if (dto.getPendingTaskCount() == 0) {
			BigDecimal good = rows.stream().map(DefectBasis::completeNum).reduce(BigDecimal.ZERO, BigDecimal::add);
			BigDecimal ng = rows.stream().map(DefectBasis::unPassNum).reduce(BigDecimal.ZERO, BigDecimal::add);
			BigDecimal total = good.add(ng);
			dto.setTotalInspectionCount(total);
			dto.setQualifiedCount(good);
			dto.setDefectCount(ng);
			if (total.signum() > 0) {
				BigDecimal rate = ng.multiply(BigDecimal.valueOf(100)).divide(total, 4, RoundingMode.HALF_UP);
				dto.setDefectRate(rate);
				dto.setQualifiedRate(BigDecimal.valueOf(100).subtract(rate));
			}
		}
		dto.setDefectRateStr(defectPercent(dto.getDefectRate()));
		dto.setQualifiedRateStr(defectPercent(dto.getQualifiedRate()));
		dto.setTrendFlag("unknown");
		return dto;
	}

	private static boolean knownDefectQuantity(DefectBasis task) {
		return task.completeNum() != null && task.completeNum().signum() >= 0
				&& task.unPassNum() != null && task.unPassNum().signum() >= 0;
	}

	private static String defectPercent(BigDecimal rate) {
		return rate == null ? "--" : rate.setScale(2, RoundingMode.HALF_UP) + "%";
	}

	/** 同一主工序可在工艺路线中重复，按原节点区分。 */
	private record DefectGroup(String processCode, String nodeCode, String materialCode, String unit) {
	}

    /** {@inheritDoc} */
    @Override
    public Map<String, Object> getProductNum(MesStatisticsRange range) {
        // 查询在时间范围内创建的工序任务
        List<MesProduceTaskEntity> completedTasks = produceTaskService.list(
                timeFilter(MesProduceTaskEntity::getCreateTime, range));

        // 这是当前工序GOOD累计量，不是物流出货量；保留业务数量的小数与未知证据。
        boolean known = completedTasks.stream()
                .allMatch(task -> task.getCompleteNum() != null && task.getCompleteNum().signum() >= 0);
        BigDecimal currentSum = known ? completedTasks.stream().map(MesProduceTaskEntity::getCompleteNum)
                .reduce(BigDecimal.ZERO, BigDecimal::add) : null;
        Map<String, Object> result = new HashMap<>();
        result.put("currentMonthSum", currentSum == null ? "--" : currentSum.stripTrailingZeros().toPlainString());
        result.put("momComparison", "--"); // 未计算历史对比
        result.put("momFlag", "unknown");
        result.put("yoyComparison", "--"); // 未计算历史对比
        result.put("yoyFlag", "unknown");

        return result;
    }

    /** {@inheritDoc} */
    @Override
    public Map<String, Object> getTaskNum(MesStatisticsRange range) {
        long currentSum = taskService.count(timeFilter(MesTaskEntity::getCreateTime, range));

        Map<String, Object> result = new HashMap<>();
        result.put("currentMonthSum", String.valueOf(currentSum));
        result.put("momComparison", "--"); // 未计算历史对比
        result.put("momFlag", "unknown");
        result.put("yoyComparison", "--"); // 未计算历史对比
        result.put("yoyFlag", "unknown");

        return result;
    }

    /** {@inheritDoc} */
    @Override
    public Map<String, Object> getWipNum(MesStatisticsRange range) {
        // 查询指定时间范围内的在制品（未完成的生产任务）
        List<MesProduceTaskEntity> wipTasks = produceTaskService.list(timeFilter(MesProduceTaskEntity::getCreateTime, range)
                .eq(MesProduceTaskEntity::getStatus, MesProduceTaskStatusEnum.PRODUCT.name()));

        long currentSum = wipTasks.size();

        Map<String, Object> result = new HashMap<>();
        result.put("currentMonthSum", String.valueOf(currentSum));
        result.put("momComparison", "--"); // 未计算历史对比
        result.put("momFlag", "unknown");
        result.put("yoyComparison", "--"); // 未计算历史对比
        result.put("yoyFlag", "unknown");

        return result;
    }

    /** {@inheritDoc} */
    @Override
    public Map<String, Object> getBadNum(MesStatisticsRange range) {
        // 查询指定时间范围内的生产任务，计算不良品数
        List<MesProduceTaskEntity> produceTasks = produceTaskService.list(timeFilter(MesProduceTaskEntity::getCreateTime, range));

        // 累计NG快照保留小数；历史脏值或未知值不能当作零。
        boolean known = produceTasks.stream()
                .allMatch(task -> task.getUnPassNum() != null && task.getUnPassNum().signum() >= 0);
        BigDecimal currentSum = known ? produceTasks.stream().map(MesProduceTaskEntity::getUnPassNum)
                .reduce(BigDecimal.ZERO, BigDecimal::add) : null;
        Map<String, Object> result = new HashMap<>();
        result.put("currentMonthSum", currentSum == null ? "--" : currentSum.stripTrailingZeros().toPlainString());
        result.put("momComparison", "--");
        result.put("momFlag", "unknown");
        result.put("yoyComparison", "--");
        result.put("yoyFlag", "unknown");

        return result;
    }

    /** {@inheritDoc} */
    @Override
    public List<MesTaskProcessVO> getTaskProgressList(MesStatisticsRange range, Integer limit) {
        List<MesTaskEntity> tasks = taskService.list(timeFilter(MesTaskEntity::getCreateTime, range)
                .select(MesTaskEntity::getCode, MesTaskEntity::getStatus, MesTaskEntity::getNoticeNum,
                        MesTaskEntity::getCompleteNum)
                .orderByDesc(MesTaskEntity::getCreateTime, MesTaskEntity::getId)
                .last("LIMIT " + (limit != null ? limit : 10)));

        return tasks.stream().map(MesStatisticsServiceImpl::workOrderProgress).toList();
    }

    /** 工单按原单产品量计算进度，执行状态独立取原单。旧看板的数量描述沿原比较口径。 */
    private static MesTaskProcessVO workOrderProgress(MesTaskEntity task) {
        BigDecimal planned = MesOperationProgress.nonnegative(task.getNoticeNum());
        BigDecimal completed = MesOperationProgress.nonnegative(task.getCompleteNum());
        BigDecimal progress = MesOperationProgress.completionPercent(completed, planned);
        MesTaskProcessVO result = new MesTaskProcessVO();
        result.setTaskCode(task.getCode());
        result.setStatusCode(task.getStatus());
        result.setPlannedNum(planned);
        result.setCompletedNum(completed);
        result.setProgress(progress);
        result.setAllNum(planned == null ? BigDecimal.ZERO : planned);
        if (progress == null) {
            result.setStatus("数量待核");
        } else if (completed.compareTo(planned) >= 0) {
            result.setStatus("已完工");
        } else if (completed.signum() > 0) {
            result.setStatus("在制");
        } else {
            result.setStatus("未开始");
        }
        return result;
    }

    /** 统计查询统一按本地时间戳比较，日历日和旧时刻分别保留各自的结束边界。 */
    private static <T> LambdaQueryWrapper<T> timeFilter(SFunction<T, LocalDateTime> column,
                                                       MesStatisticsRange range) {
        LambdaQueryWrapper<T> query = new LambdaQueryWrapper<T>().ge(column, range.start());
        if (range.endExclusive()) {
            return query.lt(column, range.end());
        }
        return query.le(column, range.end());
    }
}
