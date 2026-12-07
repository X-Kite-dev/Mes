package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.query.utils.QueryGenerator;
import com.kitex.mom.mes.dto.MesProduceTaskLocationQuery;
import com.kitex.mom.mes.dto.MesProduceTaskLocationView;
import com.kitex.mom.mes.dto.MesProduceTaskLocationView.LocatedCounts;
import com.kitex.mom.mes.dto.MesProduceTaskLocationView.LocatedPage;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import com.kitex.mom.mes.mapper.MesProduceTaskMapper;
import com.kitex.mom.mes.mapper.MesProduceTaskMapper.OriginalReference;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 工序任务工作台的实际原单定位、列表与状态数量查询。 */
@Service
@RequiredArgsConstructor
public class MesProduceTaskLookup {

	private final MesProduceTaskMapper tasks;
	private final MesActualFactoryAccessService factoryAccess;

	/**
	 * 分页查询工序任务。定位模式下在同一数据库快照核对原单身份、分页数量和行。
	 *
	 * @param page 分页参数
	 * @param query 普通使用者提交的搜索条件
	 * @param link 可空的原单定位条件
	 * @return 普通分页，或包含精确身份回执的分页
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Object page(Page<MesProduceTaskEntity> page, MesProduceTaskEntity query, MesProduceTaskLocationQuery link) {
		Location location = location(link);
		QueryWrapper<MesProduceTaskEntity> where = filters(query, location);
		where.lambda().orderByDesc(MesProduceTaskEntity::getCreateTime, MesProduceTaskEntity::getId);
		if (location != null) {
			page.setSearchCount(true);
		}
		Page<MesProduceTaskEntity> result = tasks.selectPage(page, where);
		if (location == null) {
			return result;
		}
		return new LocatedPage(result.getRecords(), result.getTotal(), result.getCurrent(), result.getSize(), location.receipt());
	}

	/**
	 * 沿同一组查询条件计算各状态数量。当前选中状态只作用于分页列表。
	 *
	 * @param query 普通查询条件
	 * @param link 可空的原单定位条件
	 * @return 普通状态计数，或带精确身份回执的状态计数
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Object counts(MesProduceTaskEntity query, MesProduceTaskLocationQuery link) {
		Location location = location(link);
		query.setStatus(null);
		QueryWrapper<MesProduceTaskEntity> where = filters(query, location);
		where.select("status", "count(*) AS total").groupBy("status");
		Map<String, Long> counts = new LinkedHashMap<>();
		for (Map<String, Object> row : tasks.selectMaps(where)) {
			if (row.get("status") instanceof String status && !status.isBlank() && row.get("total") instanceof Number total) {
				counts.put(status, total.longValue());
			}
		}
		return location == null ? counts : new LocatedCounts(counts, location.receipt());
	}

	/**
	 * 在实际授权工厂按主键查看工序任务。
	 *
	 * @param id 原工序任务主键
	 * @return 有效的同组织工序任务，不可见或缺失时为空
	 */
	public MesProduceTaskEntity detail(Long id) {
		require(id != null && id > 0, "请输入有效的工序任务主键");
		String factory = factoryAccess.require("read");
		return tasks.selectOne(new QueryWrapper<MesProduceTaskEntity>().lambda()
				.eq(MesProduceTaskEntity::getTenantId, TenantContextHolder.getTenantId())
				.eq(MesProduceTaskEntity::getFactoryCode, factory)
				.eq(MesProduceTaskEntity::getId, id));
	}

	/**
	 * 供工单详情查询原工序。父单身份和工序列表由调用方的只读事务使用同一快照。
	 */
	List<MesProduceTaskEntity> workOrderOperations(String taskCode, String taskId, String sourceTenant, String sourceFactory) {
		require(taskCode != null && !taskCode.isBlank(), "工序进度查询缺少原生产工单号");
		var query = new MesProduceTaskLocationQuery();
		query.setExactTaskCode(taskCode);
		query.setLinkedTaskId(taskId);
		query.setSourceTenant(sourceTenant);
		query.setSourceFactory(sourceFactory);
		Location location = location(query);
		var rows = tasks.selectList(new QueryWrapper<MesProduceTaskEntity>().lambda()
				.eq(MesProduceTaskEntity::getTenantId, location.tenantId())
				.eq(MesProduceTaskEntity::getFactoryCode, location.factoryCode())
				.eq(MesProduceTaskEntity::getTaskCode, location.taskCode())
				.orderByAsc(MesProduceTaskEntity::getRouteOrder, MesProduceTaskEntity::getId));
		for (MesProduceTaskEntity row : rows) {
			require(row != null && row.getId() != null && row.getId() > 0
							&& Objects.equals(row.getTenantId(), location.tenantId())
							&& Objects.equals(row.getFactoryCode(), location.factoryCode())
							&& Objects.equals(row.getTaskCode(), location.taskCode()),
					"返回的工序任务缺少身份或不属于原生产工单");
		}
		return rows;
	}

	/** 从已授权组织批量核各原工单号是否有历史歧义。 */
	Map<String, Long> orderCounts(Long tenant, String factory, Collection<String> codes) {
		Map<String, Long> counts = new LinkedHashMap<>();
		for (var row : tasks.countOriginalOrderCodes(tenant, factory, codes)) {
			counts.put(row.code(), row.total());
		}
		return counts;
	}

	/** 分页和状态计数共同使用原搜索条件及经核定的组织、原工单或原工序任务。 */
	private QueryWrapper<MesProduceTaskEntity> filters(MesProduceTaskEntity query, Location location) {
		String reportType = query.getReportType();
		String workshopCode = query.getWorkshopCode();
		query.setReportType(null);
		query.setWorkshopCode(null);
		QueryWrapper<MesProduceTaskEntity> where = QueryGenerator.initQueryWrapper(query);
		// 字典及车间选择发送完整编码，按实际键匹配。文本检索继续使用原查询构造器。
		where.lambda().eq(reportType != null && !reportType.isBlank(), MesProduceTaskEntity::getReportType, reportType)
				.eq(workshopCode != null && !workshopCode.isBlank(), MesProduceTaskEntity::getWorkshopCode, workshopCode);
		if (location != null) {
			where.lambda().eq(MesProduceTaskEntity::getTenantId, location.tenantId())
					.eq(MesProduceTaskEntity::getFactoryCode, location.factoryCode())
					.eq(location.order() != null, MesProduceTaskEntity::getTaskCode, location.taskCode())
					.eq(location.operation() != null, MesProduceTaskEntity::getId, location.operationId());
		}
		return where;
	}

	/** 旧链接使用精确编码，显式主键只接受该原单，两个定位条件并存时同时核对。 */
	private Location location(MesProduceTaskLocationQuery query) {
		if (query == null || !query.requested()) {
			return null;
		}

		String factory = factoryAccess.require("read");
		Long tenant = TenantContextHolder.getTenantId();
		Long expectedTenant = originalId(query.getSourceTenant(), "原单租户");
		String expectedFactory = originalCode(query.getSourceFactory(), "原单工厂");
		require(expectedTenant == null || expectedTenant.equals(tenant), "原单定位租户与当前登录租户不符");
		require(expectedFactory == null || expectedFactory.equals(factory), "原单定位工厂与当前所选工厂不符");

		Long taskId = originalId(query.getLinkedTaskId(), "生产工单");
		Long operationId = originalId(query.getLinkedProduceTaskId(), "工序任务");
		String taskCode = originalCode(query.getExactTaskCode(), "生产工单");
		String operationCode = originalCode(query.getExactProduceTaskCode(), "工序任务");
		require(taskId != null || operationId != null || taskCode != null || operationCode != null, "原单定位缺少工单或工序任务身份");

		OriginalReference order = null;
		if (taskId != null || taskCode != null) {
			order = original(tasks.selectOriginalOrders(tenant, factory, taskId, taskCode), taskCode, "生产工单");
			// 工序旧表通过工单号关联。即使已选中父单主键，历史同号复用也不能代替真实归属。
			if (taskId != null) {
				OriginalReference unique = original(tasks.selectOriginalOrders(tenant, factory, null, order.code()),
						order.code(), "生产工单");
				require(Objects.equals(order.id(), unique.id()), "原工单编号与主键不一致");
			}
		}

		OriginalReference operation = null;
		if (operationId != null || operationCode != null) {
			String orderCode = order == null ? null : order.code();
			operation = original(tasks.selectOriginalOperations(tenant, factory, operationId, operationCode, orderCode),
					operationCode, "工序任务");
			require(operation.taskCode() != null && !operation.taskCode().isBlank(), "指定工序任务缺少原生产工单号");
			require(orderCode == null || orderCode.equals(operation.taskCode()), "工序任务不属于指定生产工单");
		}
		return new Location(tenant, factory, order, operation);
	}

	private OriginalReference original(List<OriginalReference> rows, String expectedCode, String label) {
		require(!rows.isEmpty(), "当前工厂未找到指定的" + label);
		require(rows.size() == 1, "当前工厂存在同号的" + label + "，原单归属不唯一");
		OriginalReference original = rows.get(0);
		require("0".equals(original.delFlag()), "指定的" + label + "已删除");
		require(original.id() != null && original.id() > 0 && original.code() != null && !original.code().isBlank(),
				"指定的" + label + "缺少有效原单身份");
		require(expectedCode == null || expectedCode.equals(original.code()), label + "主键与编号不一致");
		return original;
	}

	private Long originalId(String raw, String label) {
		if (raw == null) {
			return null;
		}
		require(raw.matches("[1-9][0-9]{0,18}"), label + "主键格式无效");
		try {
			return Long.parseLong(raw);
		} catch (NumberFormatException ex) {
			throw new CheckedException(label + "主键格式无效", ex);
		}
	}

	private String originalCode(String raw, String label) {
		if (raw == null) {
			return null;
		}
		require(!raw.isBlank() && raw.equals(raw.strip()) && raw.length() <= 100
				&& raw.codePoints().noneMatch(Character::isISOControl), label + "编号格式无效");
		return raw;
	}

	private void require(boolean condition, String message) {
		if (!condition) {
			throw new CheckedException(message);
		}
	}

	/** 当前查询已经核定的组织、原工单和原工序任务。 */
	private record Location(Long tenantId, String factoryCode, OriginalReference order, OriginalReference operation) {

		private String taskCode() {
			if (order != null) {
				return order.code();
			}
			return operation == null ? null : operation.taskCode();
		}

		private Long operationId() {
			return operation == null ? null : operation.id();
		}

		private MesProduceTaskLocationView receipt() {
			return new MesProduceTaskLocationView(tenantId.toString(), factoryCode, order == null ? null : order.id().toString(),
					taskCode(), operation == null ? null : operation.id().toString(), operation == null ? null : operation.code());
		}
	}
}
