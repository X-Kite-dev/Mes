package com.kitex.mom.mes.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.entity.MesApsBatchAllocationEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.mapper.MesOutsourceTerminalPlanStore;
import com.kitex.mom.mes.mapper.MesOutsourceTerminalPlanStore.Candidate;
import com.kitex.mom.mes.mapper.MesOutsourceTerminalPlanStore.Posting;
import com.kitex.mom.mes.mapper.MesTaskMapper;
import com.kitex.mom.oms.dto.OmsOrderLifeCycleDTO;
import com.kitex.mom.oms.enums.OrderLongStateEnum;
import com.kitex.mom.plan.feign.RemotePlnIssueService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/** 归集实际委外收货及红冲，先提交本地原份额，再按 PLAN 永久回执协议独立投递。 */
@Service
@RequiredArgsConstructor
public class MesOutsourceTerminalPlanWorker {

	private final MesOutsourceTerminalPlanStore store;
	private final MesProductionTaskMutex taskMutex;
	private final MesTaskMapper taskLocks;
	private final MesTaskCommandGuard taskCommands;
	private final RemotePlnIssueService plan;
	private final ObjectMapper json;

	/**
	 * 在短事务内核定实物对冻结来源计划的增减，并同时保存 MES 净量和每条永久回写原文。
	 *
	 * @param candidate 后台候选实际租户、工厂及 WMS 过账事件
	 * @return 可尝试投递时为真。即使调用进程在返回时中断，重试只读取已提交原文
	 */
	@Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED,
			rollbackFor = Exception.class)
	public boolean prepare(Candidate candidate) {
		checkScope(candidate);
		var posting = store.lock(candidate);
		if (posting == null) {
			return false;
		}
		if (posting.shares() != null) {
			return true;
		}
		var task = lockTask(posting);
		taskCommands.requireApsInboundMutationOpen(task, null);
		var lines = store.allocations(task);
		checkBalances(task, lines);
		MesBatchInboundAllocation.mode(task).checkQuantity(posting.quantity());

		var shares = posting.originalEventId() == null
				? positive(task, lines, posting.quantity())
				: negative(posting);
		var byId = lines.stream().collect(Collectors.toMap(MesApsBatchAllocationEntity::getId, Function.identity()));
		BigDecimal delta = BigDecimal.ZERO;
		for (var share : shares) {
			var line = byId.get(Long.valueOf(share.allocationId()));
			require(line != null && Objects.equals(line.getIssueId().toString(), share.issueId())
							&& Objects.equals(line.getIssueNo(), share.issueNo())
							&& Objects.equals(task.getMatCode(), share.productCode()),
					"委外红冲的原计划份额已与冻结分配不符");
			BigDecimal amount = new BigDecimal(share.quantity());
			BigDecimal next = zero(line.getInStockQuantity()).add(amount);
			require(next.signum() >= 0 && next.compareTo(line.getAllocatedQuantity()) <= 0,
					"委外收货或红冲超过来源计划冻结余额");
			require(store.saveAllocation(line, next) == 1, "委外末序来源计划净实收保存失败");
			delta = delta.add(amount);
		}
		require(delta.compareTo(posting.originalEventId() == null ? posting.quantity() : posting.quantity().negate()) == 0,
				"委外实际入库量与来源计划份额不守恒");
		BigDecimal next = zero(task.getInStockNum()).add(delta);
		require(next.signum() >= 0 && next.compareTo(task.getNoticeNum()) <= 0, "委外末序净实收超过工单冻结量");
		require(store.saveTaskNet(task, next) == 1 && store.ready(candidate, MesPlanCompletionCodec.encode(json, shares)) == 1,
				"委外净实收或计划份额未完整保存");
		return true;
	}

	/**
	 * 在另一事务按原 PLAN 行重试。远端已成功而本地确认丢失时，同号返回原结果，后继红冲仍必须等待。
	 *
	 * @param candidate 同一实际过账事件
	 * @return 本次确认了 PLAN 受理
	 */
	@Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED,
			rollbackFor = Exception.class)
	public boolean deliver(Candidate candidate) {
		checkScope(candidate);
		var posting = store.lock(candidate);
		if (posting == null || posting.shares() == null) {
			return false;
		}
		var shares = decode(posting.shares(), posting.originalEventId() == null ? 1 : -1);
		require(shares.stream().map(share -> new BigDecimal(share.quantity()).abs())
				.reduce(BigDecimal.ZERO, BigDecimal::add).compareTo(posting.quantity()) == 0,
				"委外计划待发原份额与实际原流水不守恒");
		var result = plan.edit(shares.stream().map(share -> callback(posting, share)).toList());
		require(result != null && result.isOk() && Boolean.TRUE.equals(result.getData()), "PLAN 尚未确认委外末序原号");
		require(store.confirm(candidate) == 1, "委外末序 PLAN 确认未保存");
		return true;
	}

	/** 在前一事务回滚后登记退避，保留已冻结原件和重试凭证。 */
	@Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED,
			rollbackFor = Exception.class)
	public void retry(Candidate candidate, RuntimeException failure) {
		checkScope(candidate);
		if (store.lock(candidate) == null) {
			return;
		}
		String reason = failure instanceof CheckedException && failure.getMessage() != null
				? failure.getMessage() : "委外末序 PLAN 处理未确认：" + failure.getClass().getSimpleName();
		require(store.defer(candidate, reason) == 1, "委外末序 PLAN 重试状态未保存");
	}

	private void checkScope(Candidate candidate) {
		MesSourceQuantityPlanOutbox.background();
		require(Objects.equals(candidate.tenantId(), MesPlanCompletionOutboxService.scope(candidate.factoryCode())),
				"委外计划待发不属于当前实际租户及工厂");
	}

	/** 延用普通入库的 APS 批锁顺序，再与原委外和生产领用事务互斥。 */
	private MesTaskEntity lockTask(Posting posting) {
		var initial = store.task(posting, false);
		require(validTask(initial), "委外末序原 APS 工单或冻结批次缺失");
		require(Objects.equals(1, taskLocks.acquireApsBatchTransactionLock(initial.getApsBatchNo())),
				"未能取得原 APS 批次锁");
		taskMutex.lock(initial.getCode());
		var task = store.task(posting, true);
		require(validTask(task) && Objects.equals(initial.getCode(), task.getCode())
						&& Objects.equals(initial.getApsBatchId(), task.getApsBatchId())
						&& Objects.equals(initial.getApsBatchNo(), task.getApsBatchNo())
						&& Objects.equals(initial.getApsBatchFingerprint(), task.getApsBatchFingerprint()),
				"委外末序工单或冻结批次已发生变化");
		return task;
	}

	private boolean validTask(MesTaskEntity task) {
		return task != null && "APS_BATCH".equals(task.getResourceType())
				&& text(task.getCode()) && text(task.getMatCode()) && text(task.getApsBatchNo())
				&& task.getApsBatchId() != null && task.getApsTaskId() != null
				&& task.getApsBatchFingerprint() != null && task.getApsBatchFingerprint().matches("[0-9a-f]{64}")
				&& task.getNoticeNum() != null && task.getNoticeNum().signum() > 0;
	}

	/** 正负回写均要求工单、完整归属和净库存对应，故障时保留物理原件等待核账。 */
	private void checkBalances(MesTaskEntity task, List<MesApsBatchAllocationEntity> lines) {
		require(!lines.isEmpty() && lines.size() <= 100, "委外末序缺少完整的 APS 冻结来源");
		var ids = new HashSet<Long>();
		var issueIds = new HashSet<Long>();
		var issueNos = new HashSet<String>();
		int previousSequence = 0;
		BigDecimal total = BigDecimal.ZERO;
		BigDecimal booked = BigDecimal.ZERO;
		for (var line : lines) {
			var net = zero(line.getInStockQuantity());
			require("0".equals(line.getDelFlag()) && line.getId() != null && ids.add(line.getId())
							&& Objects.equals(task.getTenantId(), line.getTenantId())
							&& Objects.equals(task.getFactoryCode(), line.getFactoryCode())
							&& Objects.equals(task.getId(), line.getMesTaskId())
							&& Objects.equals(task.getCode(), line.getMesTaskCode())
							&& Objects.equals(task.getApsTaskId(), line.getApsTaskId())
							&& Objects.equals(task.getApsBatchId(), line.getApsBatchId())
							&& Objects.equals(task.getApsBatchNo(), line.getApsBatchNo())
							&& Objects.equals(task.getApsBatchFingerprint(), line.getApsBatchFingerprint())
							&& line.getAllocationSeq() != null && line.getAllocationSeq() > previousSequence
							&& line.getIssueId() != null && line.getIssueId() > 0 && issueIds.add(line.getIssueId())
							&& text(line.getIssueNo()) && issueNos.add(line.getIssueNo())
							&& line.getAllocatedQuantity() != null && line.getAllocatedQuantity().signum() > 0
							&& net.signum() >= 0 && net.compareTo(line.getAllocatedQuantity()) <= 0,
					"委外末序 APS 来源身份、顺序或净实收范围不符");
			previousSequence = line.getAllocationSeq();
			total = total.add(line.getAllocatedQuantity());
			booked = booked.add(net);
		}
		require(total.compareTo(task.getNoticeNum()) == 0 && booked.compareTo(zero(task.getInStockNum())) == 0,
				"委外末序 APS 冻结额度或实收余额与工单不守恒");
	}

	private List<Share> positive(MesTaskEntity task, List<MesApsBatchAllocationEntity> lines, BigDecimal quantity) {
		// 和普通入库的整件顺序/累计比例算法一致，原有净量占用继续计入各计划的剩余额度。
		var quantities = MesBatchInboundAllocation.additions(MesBatchInboundAllocation.mode(task), lines, quantity);
		var shares = new ArrayList<Share>();
		for (int i = 0; i < lines.size(); i++) {
			var line = lines.get(i);
			var delta = quantities.get(i).stripTrailingZeros();
			if (delta.signum() > 0) {
				shares.add(new Share(line.getId().toString(), line.getIssueId().toString(), line.getIssueNo(),
						task.getMatCode(), delta.toPlainString()));
			}
		}
		return List.copyOf(shares);
	}

	private List<Share> negative(Posting posting) {
		// 整份红冲只释放同一轮正向原份额，绝不按今天的合批比例重新分摊。
		return decode(store.originalShares(posting), 1).stream()
				.map(share -> new Share(share.allocationId(), share.issueId(), share.issueNo(), share.productCode(),
						new BigDecimal(share.quantity()).negate().toPlainString()))
				.toList();
	}

	private List<Share> decode(String original, int sign) {
		require(original != null && original.length() <= 100_000, "委外计划份额原文缺失或超限");
		try {
			List<Share> shares = json.readValue(original, new TypeReference<>() { });
			require(shares != null && !shares.isEmpty() && shares.size() <= 100, "委外计划份额原文无实际来源");
			var lines = new HashSet<String>();
			var plans = new HashSet<String>();
			for (var share : shares) {
				require(share != null && text(share.allocationId()) && lines.add(share.allocationId())
								&& text(share.issueId()) && plans.add(share.issueId())
								&& text(share.issueNo()) && text(share.productCode()) && text(share.quantity())
								&& new BigDecimal(share.quantity()).signum() == sign,
						"委外计划原份额缺少来源或增减方向有误");
			}
			return shares;
		} catch (JsonProcessingException | NumberFormatException failure) {
			throw new CheckedException("委外计划份额原文无法核对", failure);
		}
	}

	private OmsOrderLifeCycleDTO callback(Posting posting, Share share) {
		var callback = new OmsOrderLifeCycleDTO();
		callback.setRequestId("MES:OUTSOURCE_TERMINAL_524:" + posting.candidate().eventId() + ":" + share.issueId());
		callback.setNo(share.issueNo());
		callback.setProductCode(share.productCode());
		callback.setType("mes");
		callback.setStatus(OrderLongStateEnum.WAREHOUSE.getCode());
		callback.setFinishNum(new BigDecimal(share.quantity()));
		callback.setContent("委外末序交仓=" + posting.handoverId() + "，实际 WMS 流水=" + posting.ledgerFlowId());
		return callback;
	}

	private static BigDecimal zero(BigDecimal value) {
		return Objects.requireNonNullElse(value, BigDecimal.ZERO);
	}

	private static boolean text(String value) {
		return value != null && !value.isBlank();
	}

	/**
	 * @param allocationId 原 MES 合批分配主键
	 * @param issueId 来源计划主键，用于永久回写编号
	 * @param issueNo 来源计划下达号
	 * @param productCode 实际工单产品
	 * @param quantity 原产品基本单位的净增减量，精确十进制文本
	 */
	private record Share(String allocationId, String issueId, String issueNo, String productCode, String quantity) {
	}
}
