package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.enums.ReportModeEnum;
import com.kitex.mom.mes.mapper.MesPanelChildContinuationMapper;
import com.kitex.mom.mes.mapper.MesPanelChildContinuationMapper.Source;
import com.kitex.mom.mes.util.MesFrozenExecutionGraph;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 首次续站核原后继或实际跨物料接收派工，后续工序使用已接收工单的正常单件履历。 */
@Component
@RequiredArgsConstructor
public class MesPanelChildContinuation {
	private final MesPanelChildContinuationMapper mapper;

	/**
	 * 在调用者已核验的组织范围内查找规范码。保留已知子板的部署或原库存异常。
	 * @param tenant 当前实名租户
	 * @param factory 当前实际工厂
	 * @param identifiers 扫码输入及同次查询的规范码候选
	 * @return 规范码到原来源的对应关系
	 */
	public Map<String, Child> lookup(long tenant, String factory, Collection<String> identifiers) {
		if (identifiers.isEmpty() || !mapper.hasPhysicalOutput()) {
			return Map.of();
		}
		var keys = mapper.childKeys(tenant, factory, identifiers);
		if (keys.isEmpty()) {
			return Map.of();
		}
		boolean deployed = mapper.hasContinuation();
		boolean crossMaterial = deployed && mapper.hasCrossMaterial();
		Map<String, Child> result = new LinkedHashMap<>();
		for (var key : keys) {
			Source source = null;
			if (deployed) {
				source = crossMaterial ? mapper.sourceWithCrossMaterial(tenant, factory, key.outputId())
						: mapper.source(tenant, factory, key.outputId());
			}
			String unavailable = deployed ? "无法核实子板拆板原报工或板位凭证"
					: "子板续站尚未安装，请完成累计升级 V4 第 509 节";
			Child child = new Child(source, source == null ? unavailable : null);
			if (result.putIfAbsent(key.identifier(), child) != null) {
				throw new CheckedException("子板标识关联多条原拆板输出，请核对原凭证");
			}
		}
		return result;
	}

	/** 报工阶段按同一次解析的扫码原值和规范码重读；已知子板 SN 不能被映射改绑。 */
	Child forReport(MesTaskArrangeEntity arrange, String submitted, String canonical) {
		var codes = new LinkedHashSet<String>();
		if (submitted != null && !submitted.isBlank()) {
			codes.add(submitted);
		}
		if (canonical != null && !canonical.isBlank()) {
			codes.add(canonical);
		}
		return select(lookup(arrange.getTenantId(), arrange.getFactoryCode(), codes), submitted, canonical);
	}

	/** 验证规范码解析遵守原子板 SN 身份，再返回匹配的原来源。 */
	public Child select(Map<String, Child> candidates, String submitted, String canonical) {
		if (candidates.isEmpty()) {
			return null;
		}
		require(Objects.equals(submitted, canonical) || submitted == null || !candidates.containsKey(submitted),
				"扫描的是已拆子板 SN，当前映射不得改写其原标识");
		return canonical == null ? null : candidates.get(canonical);
	}

	/**
	 * 核对所选实际派工。原工单须由原报工的直接后继接续，跨物料由子板工单的实际首节点接收。
	 * 首次从单件良品入口办理，完成接收后只能沿已接收工单的单件履历校验。
	 * @return 首次续站的服务器证据，普通标识或已完成首次续站时为空
	 */
	public Source firstPass(Child child, MesTaskArrangeEntity arrange, MesProduceTaskEntity current,
			List<MesProduceTaskEntity> predecessors, ReportModeEnum mode, boolean approvedReturn, boolean goodReport) {
		if (child == null) {
			return null;
		}
		if (child.problem() != null) {
			throw new CheckedException(child.problem());
		}
		Source source = child.source();
		require(Objects.equals(source.materialCode(), arrange.getMatCode()),
				"当前派工的生产物料与子板冻结物料不一致");
		require(MesFrozenExecutionGraph.NODE_EXECUTION_V1.equals(current.getRouteExecutionSchemaVersion()),
				"子板续站需要原工单的冻结路线节点");
		if (source.activeReportId() != null) {
			require(Objects.equals(source.activeTaskCode(), arrange.getTaskCode()), "该子板已由其他工单接收");
			require(mode == ReportModeEnum.ONE_CODE || mode == ReportModeEnum.PACKAGE_ONE_CODE,
					"已拆子板后续工序须使用可保留单件 SN 的报工方式");
			boolean recordedStart = source.crossMaterial() && Objects.equals(source.activeProduceTaskCode(), current.getCode());
			require(approvedReturn || recordedStart || !predecessors.isEmpty(), "子板不能在其他首站重新报工");
			return null;
		}
		require(source.blockReason() == null, source.blockReason());
		require(goodReport && mode == ReportModeEnum.ONE_CODE && !approvedReturn,
				"子板首次接续请使用单件码良品报工");
		if (source.crossMaterial()) {
			require(!Objects.equals(source.taskCode(), arrange.getTaskCode()) && predecessors.isEmpty(),
					"跨物料子板须由子板物料的接收工单首节点办理");
			return source;
		}
		require(Objects.equals(source.taskCode(), arrange.getTaskCode()),
				"子板缺跨物料接收凭证，请核对原拆板规格及工单");
		require(predecessors.stream().anyMatch(parent -> Objects.equals(parent.getCode(), source.predecessorCode())),
				"当前工序不是该子板原报工的直接后继节点");
		return source;
	}

	/** 仅精确原报工所属实际前序可用拆板出生凭证替代。 */
	public List<MesProduceTaskEntity> remainingPredecessors(List<MesProduceTaskEntity> predecessors, Source firstPass) {
		if (firstPass == null) {
			return predecessors;
		}
		return predecessors.stream().filter(node -> !Objects.equals(node.getCode(), firstPass.predecessorCode())).toList();
	}

	/** 在原报工事务锁内扣减整件子板；数据库复核所选库存并与过站、原命令一起提交。 */
	@Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
	public void consume(Source source, MesTaskReportEntity report) {
		if (source == null) {
			return;
		}
		var actor = SecurityUtils.getUser();
		require(actor != null, "子板续站需要实名报工账号");
		require(mapper.consume(report.getTenantId(), report.getFactoryCode(), report.getId(), source.outputId(),
				source.stockId(), IdWorker.getId(), actor.getUsername()), "子板原库存扣减失败，整次报工已取消");
	}

	/** 仅从原正式审批执行恢复同一库存行。已冲销原请求在调用者处回放。 */
	@Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
	public void restore(MesTaskReportEntity report, String childRequest) {
		if (!mapper.hasContinuation() || !mapper.hasActivePass(report.getTenantId(), report.getFactoryCode(), report.getId())) {
			return;
		}
		var authority = MesReportReverseExecutionAuthority.requireCurrent();
		var scope = authority.scopes.get(report.getId());
		require(scope != null && Objects.equals(scope.getChildReverseRequestId(), childRequest),
				"子板原报工未包含在本次异岗批准的冲销范围内");
		require(mapper.restore(report.getTenantId(), report.getFactoryCode(), report.getId(), authority.requestId,
				childRequest, IdWorker.getId(), authority.reviewerId, authority.reviewerCode),
				"子板原库存恢复失败，整次冲销已取消");
	}

	/** 记录扫码候选已识别但尚不可执行的原因，或者当前可信来源。 */
	public record Child(Source source, String problem) {
	}

	private static void require(boolean condition, String message) {
		if (!condition) {
			throw new CheckedException(message);
		}
	}
}
