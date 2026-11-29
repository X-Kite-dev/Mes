package com.kitex.mom.qms.service.impl;

import static com.kitex.mom.qms.service.impl.QmsInspectionEvidenceChecks.require;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.qms.dto.inspection.QmsOperationInspection.Item;
import com.kitex.mom.qms.dto.inspection.QmsOperationInspection.Query;
import com.kitex.mom.qms.dto.inspection.QmsOperationInspection.View;
import com.kitex.mom.qms.entity.QmsInspectionProcedureTaskEntity;
import com.kitex.mom.qms.mapper.QmsInspectionProcedureTaskMapper;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** 计划、生产岗位从报检来源核原任务。办理状态和冻结依据在同一数据库快照内读取。 */
@Service
@RequiredArgsConstructor
public class QmsOperationInspectionQuery {

	private final QmsInspectionProcedureTaskMapper tasks;
	private final QmsInspectionBasisService basis;

	/** 沿用原检验依据的岗位和工厂读权限。不能用另一工单、同名工序或另一次报检的任务代替。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public View read(Query query) {
		String factory = FactoryContextHolder.getFactoryCode();
		Long tenant = TenantContextHolder.getTenantId();
		require(Objects.equals(factory, query.factoryCode()), "工厂已变化，请从原工单重新打开");
		var frozen = basis.view("PROCEDURE", query.inspectionId());
		var task = tasks.selectOne(Wrappers.<QmsInspectionProcedureTaskEntity>lambdaQuery()
				.eq(QmsInspectionProcedureTaskEntity::getTenantId, tenant)
				.eq(QmsInspectionProcedureTaskEntity::getFactoryCode, factory)
				.eq(QmsInspectionProcedureTaskEntity::getId, query.inspectionId())
				.eq(QmsInspectionProcedureTaskEntity::getOrderNo, query.orderCode())
				.eq(QmsInspectionProcedureTaskEntity::getSourceTaskCode, query.operationCode())
				.eq(QmsInspectionProcedureTaskEntity::getProcessCode, query.processCode())
				.eq(QmsInspectionProcedureTaskEntity::getLabelType, query.stage()));
		require(task != null && Objects.equals(task.getSourceRequestId(), query.sourceRequestId()),
				"质检任务与原工单、工序或报检请求不一致，请核对 MES 原记录");

		var snapshot = frozen.current();
		String node = null;
		String orderId = task.getOrderId();
		if (snapshot != null) {
			var origin = snapshot.task();
			require(Objects.equals(origin.orderId(), task.getOrderId()) && Objects.equals(origin.orderNo(), task.getOrderNo())
							&& Objects.equals(origin.sourceTaskCode(), task.getSourceTaskCode())
							&& Objects.equals(origin.sourceRequestId(), task.getSourceRequestId())
							&& Objects.equals(origin.processCode(), task.getProcessCode()) && Objects.equals(origin.labelType(), task.getLabelType())
							&& Objects.equals(origin.standardId(), task.getStandardId()),
					"冻结检验依据与实际报检来源或标准不一致");
			var production = snapshot.productionContext();
			node = production == null ? null : production.routeNodeCode();
			// 部分历史报检只在冻结生产依据中留存工单主键。两处都有值时必须相符。
			if (production != null) {
				require(Objects.equals(production.orderCode(), task.getOrderNo())
								&& Objects.equals(production.operationCode(), task.getSourceTaskCode())
								&& Objects.equals(production.requestId(), task.getSourceRequestId())
								&& (orderId == null || orderId.equals(production.orderId())),
						"质检任务与冻结生产来源不一致");
				orderId = production.orderId();
			}
			require(node == null || query.routeNodeCode() == null || node.equals(query.routeNodeCode()),
					"冻结质检节点与所选工序任务不一致");
		}
		require(Objects.equals(query.orderId(), orderId), "质检原任务未能核实为所选生产工单");
		var source = new Query(task.getId(), factory, orderId, task.getOrderNo(), task.getSourceTaskCode(),
				task.getProcessCode(), task.getLabelType(), task.getSourceRequestId(), node);
		List<Item> items = snapshot == null ? List.of() : snapshot.bindings().stream()
				.map(item -> new Item(item.id().toString(), item.name(), item.demand(), item.testMethod(), item.checkType(),
						item.lowerLimit(), item.upperLimit(), item.totalNum(), item.ac(), item.re()))
				.toList();
		String standard = snapshot == null ? task.getStandardName() : snapshot.plan().standardName();
		if (standard == null || standard.isBlank()) {
			standard = Objects.toString(task.getStandardId(), null);
		}
		return new View(tenant.toString(), source, task.getStatus(), task.getResult(), task.getUsableNum(),
				task.getNum(), task.getInspectionNum(), task.getHandleResult(), standard,
				snapshot == null ? null : snapshot.revision(), snapshot == null ? null : snapshot.plan().method(), items);
	}
}
