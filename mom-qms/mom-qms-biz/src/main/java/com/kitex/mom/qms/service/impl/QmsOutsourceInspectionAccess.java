package com.kitex.mom.qms.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.component.PermissionService;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mdm.dto.MdmFactoryAccessCheck;
import com.kitex.mom.mdm.feign.RemoteMdmFactoryAccessService;
import com.kitex.mom.mdm.feign.RemoteWarehouseService;
import com.kitex.mom.qms.entity.QmsInspectionPurchaseTaskEntity;
import com.kitex.mom.qms.mapper.QmsOutsourceInspectionStore;
import com.kitex.mom.qms.mapper.QmsOutsourceInspectionStore.Binding;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;

/** 校验实际人员、租户、工厂及原仓权限，并限定原来料查询可读取的正式委外任务。 */
@Service
@RequiredArgsConstructor
public class QmsOutsourceInspectionAccess {

	private static final String WAREHOUSE_VIEW = "wms_specialMovement_view";

	private final PermissionService permissions;
	private final RemoteMdmFactoryAccessService factories;
	private final RemoteWarehouseService warehouses;
	private final QmsOutsourceInspectionStore store;

	/** 核验实际租户、工厂及实名人员在该工厂的读写权限。 */
	Actor requireFactory(boolean write) {
		Actor actor = currentActor();
		require(actor != null, "委外实收检验须实名登录并选择实际工厂");
		require(factoryAllowed(actor, write), "当前人员没有该工厂所需权限");
		return actor;
	}

	/** 跨域批量回读允许该工厂质检查看、仓库总按钮或已核验原仓的仓库按钮。 */
	Actor requireProofRead(String warehouse) {
		require(literal(warehouse), "请选择实际实收仓库");
		Actor actor = requireFactory(false);
		if (!permissions.hasPermission("purchaseTask:show")) {
			requireWarehouseView(actor, warehouse);
		}
		return actor;
	}

	/** 登记重放基于已冻结的仓库，仍核当前操作人对原仓的查看权限。 */
	void requireWarehouseView(Actor actor, String warehouse) {
		require(literal(warehouse), "请选择实际实收仓库");
		if (permissions.hasPermission(WAREHOUSE_VIEW)) {
			return;
		}
		require(permissions.hasPermission(WAREHOUSE_VIEW + "_" + warehouse), "当前人员没有该原仓质检回读权限");
		var response = warehouses.getByCode(warehouse);
		var row = response == null ? null : response.getData();
		require(response != null && response.isOk() && row != null
						&& Objects.equals(row.getTenantId(), actor.tenantId())
						&& Objects.equals(row.getFactoryCode(), actor.factoryCode())
						&& Objects.equals(row.getWarehouseCode(), warehouse),
				"原实收仓库不属于当前工厂或仓库归属暂无法核验");
	}

	/** 委外样本填报需原来料权限和实际工厂写授权，签发另核上报按钮。 */
	Actor requireSampling() {
		require(permissions.hasPermission("purchaseTask:show", "purchaseTask:submit"),
				"当前人员没有委外来料质检权限");
		return requireFactory(true);
	}

	boolean canSign() {
		return permissions.hasPermission("purchaseTask:submit");
	}

	/** 旧任务沿原合同读取，正式委外任务的精确 ID 读取另核当前人员及数据归属。 */
	public boolean checkNativeRead(Long taskId) {
		if (!store.containsTask(taskId)) {
			return false;
		}
		require(permissions.hasPermission("purchaseTask:show"), "当前人员没有委外质检查看权限");
		Actor actor = requireFactory(false);
		require(store.findTask(actor.tenantId(), actor.factoryCode(), taskId, false) != null,
				"当前工厂未找到该来料质检任务");
		return true;
	}

	/** 旧接口可修改采购来料；委外原件只允许写入实际样本和正式签发。 */
	void requireOrdinaryTask(Long taskId) {
		require(!store.containsTask(taskId), "委外实收检验使用原件样本及签发办理，不能通过此入口修改或处置");
	}

	/** 旧采购关联查询按物料、供应商、批号匹配时排除逐件实收任务。 */
	void excludeFromPurchaseLookup(QueryWrapper<QmsInspectionPurchaseTaskEntity> query) {
		if (store.installed()) {
			query.apply(QmsOutsourceInspectionStore.LEGACY_TASKS);
		}
	}

	/** 分页和数量统计使用同一可见范围，缺少 §517 时沿旧表查询。 */
	Actor restrictNativeList(List<QueryWrapper<QmsInspectionPurchaseTaskEntity>> queries) {
		if (!store.installed()) {
			return null;
		}
		Actor actor = currentActor();
		if (actor != null && permissions.hasPermission("purchaseTask:show")
				&& store.containsScope(actor.tenantId(), actor.factoryCode()) && factoryAllowed(actor, false)) {
			for (var query : queries) {
				query.apply(QmsOutsourceInspectionStore.SCOPED_TASKS, actor.tenantId(), actor.factoryCode());
			}
			return actor;
		}
		for (var query : queries) {
			query.apply(QmsOutsourceInspectionStore.LEGACY_TASKS);
		}
		return null;
	}

	/** 对已授权的当前页一次回读来源标签，原生实体不增加持久字段。 */
	void markNativeList(Actor actor, List<QmsInspectionPurchaseTaskEntity> tasks) {
		if (actor == null) {
			return;
		}
		var known = store.pageTasks(actor.tenantId(), actor.factoryCode(),
				tasks.stream().map(QmsInspectionPurchaseTaskEntity::getId).toList());
		for (var task : tasks) {
			if (known.contains(task.getId())) {
				task.setSourceType(QmsOutsourceInspectionStore.SOURCE_TYPE);
			}
		}
	}

	/** 录入和签发都先按实际范围锁住同一个委外绑定。 */
	Binding lockTask(Actor actor, Long taskId) {
		Binding row = store.findTask(actor.tenantId(), actor.factoryCode(), taskId, true);
		require(row != null, "当前工厂未找到该委外来料质检任务");
		return row;
	}

	private Actor currentActor() {
		var auth = SecurityUtils.getAuthentication();
		var user = SecurityUtils.getUser();
		Long tenant = TenantContextHolder.getTenantId();
		String factory = FactoryContextHolder.getFactoryCode();
		String token = SecurityUtils.getToken();
		if (auth == null || !auth.isAuthenticated() || user == null || user.getId() == null || user.getId() <= 0
				|| tenant == null || tenant <= 0 || !tenant.equals(user.getTenantId())
				|| TenantContextHolder.getTenantSkip() || Boolean.TRUE.equals(FactoryContextHolder.getFactorySkip())
				|| !literal(factory) || token == null || token.isBlank() || user.getUsername().isBlank()
				|| !Objects.equals(auth.getName(), user.getUsername())) {
			return null;
		}
		return new Actor(tenant, factory, user.getId(), user.getUsername());
	}

	private boolean factoryAllowed(Actor actor, boolean write) {
		var response = factories.check(new MdmFactoryAccessCheck().setUserId(actor.userId())
				.setFactoryCode(actor.factoryCode()).setRequiredPermission(write ? "write" : "read"));
		require(response != null && response.isOk() && response.getData() != null, "当前工厂授权暂无法核验");
		return Boolean.TRUE.equals(response.getData());
	}

	static boolean literal(String value) {
		return code(value) && value.indexOf('*') < 0 && value.indexOf('?') < 0;
	}

	static boolean code(String value) {
		return value != null && !value.isBlank() && value.length() <= 100;
	}

	static void require(boolean condition, String message) {
		if (!condition) {
			throw new CheckedException(message);
		}
	}

	/**
	 * @param tenantId 当前登录人员所属的实租户
	 * @param factoryCode 已选择的实际工厂，用于另核权限
	 * @param userId 当前登录人员主键
	 * @param username 当前人员的实名账号，与原生质检审计字段同口径
	 */
	record Actor(Long tenantId, String factoryCode, Long userId, String username) {
	}
}
