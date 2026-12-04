package com.kitex.mom.mes.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.security.component.PermissionService;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.entity.MesReportReverseRequestEntity;
import com.kitex.mom.mes.dto.MesReportReverseRequestDTO.ReturnAllocation;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.mapper.MesDispatchHistoryMapper;
import com.kitex.mom.mes.mapper.MesInspectedCorrectionMapper;
import com.kitex.mom.mes.support.MesQualityEvidenceSupport;
import com.kitex.mom.mes.support.MesQualityEvidenceSupport.TaskReference;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/** 含检报工从各阶段原退件核定可减少的待判产量；每个阶段分别扣同一数量。 */
@Service
@RequiredArgsConstructor
public class MesInspectedCorrection {
	private final MesInspectedCorrectionMapper ledger;
	private final MesDispatchHistoryMapper dispatch;
	private final PermissionService permissions;
	private static final ObjectMapper JSON = new ObjectMapper();

	/**
	 * 单次签收的可分摊数。
	 * @param version 原撤回序号
	 * @param remaining 已签收、尚未重交或核减的整件数
	 */
	record Share(int version, int remaining) {
	}

	/**
	 * 一个质检阶段的完整交接凭证。
	 * @param task 原检验任务主键
	 * @param evidence 原任务、交接流水与签收人快照
	 * @param shares 按交接先后排列的可用份额
	 */
	record Stage(long task, String evidence, List<Share> shares) {
	}

	/**
	 * 待审申请冻结的退件范围。
	 * @param limit 所有阶段共同证明的整件数上限（含）
	 * @param stages 本报工实际经过的质检阶段
	 */
	record Basis(int limit, List<Stage> stages) {
	}

	/** 单阶段在车间可使用的签收，以及仍由质检持有或尚未点收的件数。 */
	private record StageBalance(List<Share> shares, long away) {
	}

	/** 权限或安装条件尚未具备时，允许恢复后沿原申请复核。 */
	static final class Unavailable extends CheckedException {
		Unavailable(String message) {
			super(message);
		}
	}

	static boolean pending(MesTaskReportEntity report) {
		return "PENDING".equals(report.getQualityQuantityStatus()) || "PARTIAL".equals(report.getQualityQuantityStatus());
	}

	/** 执行时持有生产原单及每个原检验任务锁；无法核实任一实际来源时不能用其他阶段的退件补足。 */
	Basis capture(MesTaskReportEntity report, MesTaskArrangeEntity arrange, boolean lock) {
		for (String p : List.of("procedureTask:show", "mesTaskArrange:show", "mesTaskReport:show", "mesInspectionGenRecord:show")) {
			if (!permissions.hasPermission(p)) {
				throw new Unavailable("当前岗位缺少原报工或质检来源查看权限");
			}
		}
		if (!ledger.installed()) {
			throw new Unavailable("含检报工部分纠正需要 V4 第442节及原检验份额取证权限");
		}
		var balance = MesReportOutputBalance.read(report);
		require(balance.pending() != null && balance.pending().signum() > 0 && report.getReportUnit() != null
				&& !report.getReportUnit().isBlank(), "原报工待判量或生产单位未核平");
		var refs = MesQualityEvidenceSupport.reportTasks(report).stream()
				.sorted(Comparator.comparingLong(TaskReference::inspectionId)).toList();
		require(!refs.isEmpty() && refs.stream().map(TaskReference::inspectionId).distinct().count() == refs.size()
				&& refs.stream().allMatch(i -> i.recordId() != null && i.requestId() != null
						&& i.requestId().startsWith("MES_QMS_V2:") && Objects.equals(i.taskCode(), report.getTaskCode())
						&& Objects.equals(i.operationCode(), report.getProduceTaskCode())), "报工未留存唯一完整的原报检清单");
		require(dispatch.uniqueReportSource(arrange), "原报工的工单、工序或派工归属不唯一");
		var records = dispatch.qualityRecords(arrange, refs.stream().map(TaskReference::recordId).toList());
		String ids = refs.stream().map(i -> Long.toString(i.inspectionId())).collect(Collectors.joining(","));
		int limit = balance.effective().setScale(0, java.math.RoundingMode.CEILING).subtract(BigDecimal.ONE)
				.max(BigDecimal.ZERO).min(balance.pending()).min(BigDecimal.valueOf(Integer.MAX_VALUE)).intValue();
		List<Stage> stages = new ArrayList<>();
		long away = 0;
		for (var ref : refs) {
			require(records.stream().filter(r -> Objects.equals(r.getId(), ref.recordId())
					&& Objects.equals(r.getSourceRequestId(), ref.requestId()) && Objects.equals(r.getInspectionId(), ref.inspectionId())
					&& Objects.equals(r.getInspectionType(), ref.stage())).count() == 1, "原报检记录已变化");
			String raw;
			try {
				raw = ledger.basis(report, arrange.getId(), ref, ids, lock);
			} catch (org.springframework.dao.CannotAcquireLockException busy) {
				throw new Unavailable("质检任务正在办理，请稍后沿原申请重试");
			}
			var stage = parse(raw);
			require(!stage.has("reason"), stage.path("reason").asText());
			var spent = parse(ledger.spent(report, ref.inspectionId()));
			StageBalance quantities = stageBalance(stage.required("entries"), spent);

			long credit = quantities.shares().stream().mapToLong(Share::remaining).sum();
			away = Math.addExact(away, quantities.away());
			BigDecimal onFloor = balance.pending().subtract(BigDecimal.valueOf(away)).max(BigDecimal.ZERO);
			limit = Math.min(limit, onFloor.min(BigDecimal.valueOf(credit)).min(BigDecimal.valueOf(Integer.MAX_VALUE)).intValue());
			stages.add(new Stage(ref.inspectionId(), raw, quantities.shares()));
		}
		return new Basis(limit, List.copyOf(stages));
	}

	/** 按原交接版本回放，重交的实物优先占用先前已签收的可用退件。 */
	private static StageBalance stageBalance(JsonNode entries, JsonNode spent) {
		var credits = new ArrayDeque<Share>();
		long net = 0;
		long unsigned = 0;
		for (var row : entries) {
			int n = row.required("quantity").intValue();
			if (row.required("original").isNull()) {
				net += n;
				// 重交优先冲掉可证明在车间的原退件。流水按实际版本排序。
				reissue(credits, n);
			} else {
				net -= n;
				if (row.required("signer").isNull()) {
					unsigned += n;
				} else {
					int version = row.required("version").intValue();
					int used = spent.path(Integer.toString(version)).asInt(0);
					require(used >= 0 && used <= n, "原退件的已核减份额异常");
					if (n > used) {
						credits.addLast(new Share(version, n - used));
					}
				}
			}
		}
		require(net >= 0, "原报工实物交接净量异常");
		return new StageBalance(List.copyOf(credits), net + unsigned);
	}

	private static void reissue(Deque<Share> credits, int issued) {
		while (issued > 0 && !credits.isEmpty()) {
			var first = credits.removeFirst();
			if (first.remaining() > issued) {
				credits.addFirst(new Share(first.version(), first.remaining() - issued));
			}
			issued -= Math.min(issued, first.remaining());
		}
	}

	/** 每一阶段独立按原签收件数分配，任一行保存失败由外层批准事务全部回滚。 */
	void allocate(MesTaskReportEntity report, long request, Basis basis, BigDecimal amount) {
		validateAmount(basis, amount);
		for (var stage : basis.stages()) {
			int remaining = amount.intValueExact();
			for (var share : stage.shares()) {
				int take = Math.min(remaining, share.remaining());
				require(ledger.use(report, request, stage.task(), share.version(), take) == 1, "原退件分配未登记");
				remaining -= take;
				if (remaining == 0) {
					break;
				}
			}
			require(remaining == 0, "该检验阶段已签收数量不足");
		}
	}

	/** 原申请有签收依据且已批准后，从本域实际分摊账回读入账件数。 */
	List<ReturnAllocation> allocations(MesReportReverseRequestEntity request) {
		if (!"APPROVED".equals(request.getStatus()) || !"PARTIAL_QUANTITY".equals(request.getCorrectionMode())
				|| !parse(request.getEvidenceSnapshot()).has("inspectedReturnBasis")) {
			return List.of();
		}
		return ledger.allocations(request);
	}

	static void validateAmount(Basis basis, BigDecimal amount) {
		require(basis != null && amount != null && amount.signum() > 0 && amount.stripTrailingZeros().scale() <= 0
				&& amount.compareTo(BigDecimal.valueOf(basis.limit())) <= 0, "纠正须为整件且不超过各检验阶段的共同可核减量");
	}

	static String frozen(Basis basis) {
		try {
			return JSON.writeValueAsString(basis);
		} catch (java.io.IOException ex) {
			throw new CheckedException("签收份额无法冻结", ex);
		}
	}

	private static JsonNode parse(String raw) {
		try {
			return JSON.readTree(raw);
		} catch (java.io.IOException ex) {
			throw new CheckedException("无法读取原退件份额", ex);
		}
	}

	private static void require(boolean condition, String message) {
		if (!condition) {
			throw new CheckedException(message);
		}
	}
}
