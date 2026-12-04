package com.kitex.mom.wms.service.special;

import com.kitex.common.security.component.PermissionService;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mdm.dto.MdmFactoryAccessCheck;
import com.kitex.mom.mdm.entity.MdmWarehouseEntity;
import com.kitex.mom.mdm.feign.RemoteMdmFactoryAccessService;
import com.kitex.mom.mdm.feign.RemoteWarehouseService;
import com.kitex.mom.wms.dto.WmsSpecialMovementDTO.Direction;
import com.kitex.mom.wms.service.WmsAllocationMobileReceiptService;
import com.kitex.mom.wms.service.WmsWarehouseBusinessGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Objects;

import static com.kitex.mom.wms.service.special.WmsSpecialRules.*;

/**
 * 特殊收发的实名工厂授权、原仓按钮及仓库作业配置核验。
 */
@Service
@RequiredArgsConstructor
public class WmsSpecialAccess {
	private final PermissionService permissions;
	private final RemoteMdmFactoryAccessService factories;
	private final RemoteWarehouseService warehouses;
	private final WmsWarehouseBusinessGuard business;

	public record Scope(Long tenant, String factory, String warehouse, String operator, Long userId) {
	}

	/**
	 * @param tenant 当前实名租户
	 * @param factory 当前工厂编码，查询前另核人员绑定
	 * @param operator 当前操作账号
	 * @param userId 当前实际人员主键
	 */
	record Actor(Long tenant, String factory, String operator, Long userId) {
		Scope atWarehouse(String warehouse) {
			field(warehouse, 100, true, "实际仓库");
			require(!warehouse.matches(".*[?*].*"), "请选择实际仓库");
			return new Scope(tenant, factory, warehouse, operator, userId);
		}
	}

	/**
	 * 核实名人员、工厂和原仓查询按钮，办理时核工厂写授权。
	 *
	 * @param warehouse 实际原仓
	 * @param write 是否办理写入
	 * @return 原业务仓库权限上下文
	 */
	public Scope scope(String warehouse, boolean write) {
		var actor = actor();
		var scope = actor.atWarehouse(warehouse);
		require(factoryAllowed(actor, write), "未获得当前工厂授权");
		requireAction(scope, "view");
		return scope;
	}

	/** 先取得非跳过的实名组织，便于按实际工厂查找关联原仓。 */
	Actor actor() {
		var actual = WmsAllocationMobileReceiptService.requireScope();
		var user = SecurityUtils.getUser();
		require(user.getId() != null && Objects.equals(user.getTenantId(), actual.tenantId()),
				"特殊收发需要实际租户的实名身份");
		return new Actor(actual.tenantId(), actual.factoryCode(), actual.operatorCode(), user.getId());
	}

	/**
	 * 同一证明供仓库原单与 MES 工序读取。实际原仓查看由调用方按证明范围逐项核准。
	 *
	 * @return 已授权在当前工厂读取的实名租户及人员
	 */
	Actor outsourceMoveReader() {
		var actor = actor();
		requireMesOutsourceUser(actor.userId());
		require(factoryAllowed(actor, false), "未获得当前工厂授权");
		return actor;
	}

	/** 授权服务的失败与明确拒绝保持不同结果。 */
	boolean factoryAllowed(Actor actor, boolean write) {
		var response = factories.check(
				new MdmFactoryAccessCheck().setUserId(actor.userId()).setFactoryCode(actor.factory())
						.setRequiredPermission(write ? "write" : "read"));
		require(response != null && response.isOk() && response.getData() != null, "当前工厂授权核验失败");
		return Boolean.TRUE.equals(response.getData());
	}

	public boolean allowed(Scope scope, String action) {
		var code = "wms_specialMovement_" + action;
		return permissions.hasPermission(code, code + "_" + scope.warehouse());
	}

	/** 跨服务联查及来源验证保留当前实际人员的登录令牌。 */
	static void requireMesOutsourceUser(Long userId) {
		String token = SecurityUtils.getToken();
		require(userId != null && userId > 0 && token != null && !token.isBlank(),
				"MES委外需要当前实名人员的访问令牌");
	}

	public void requireAction(Scope scope, String action) {
		require(allowed(scope, action), "当前账号没有该仓库的特殊收发操作权限");
	}

	public MdmWarehouseEntity snapshot(Scope scope) {
		var response = warehouses.getByCode(scope.warehouse());
		var row = response == null ? null : response.getData();
		require(response != null && response.isOk() && row != null &&
				Objects.equals(row.getTenantId(), scope.tenant()) &&
				Objects.equals(row.getFactoryCode(), scope.factory()) &&
				Objects.equals(row.getWarehouseCode(), scope.warehouse()), "实际仓库不存在或组织不一致");
		return row;
	}

	public MdmWarehouseEntity warehouse(Scope scope) {
		var row = snapshot(scope);
		require(Boolean.TRUE.equals(row.getStatus()), "当前仓库已停用，不能开始新的实物作业");
		return row;
	}

	public MdmWarehouseEntity checkOperation(Scope scope, Direction direction, boolean mobile) {
		var row = warehouse(scope);
		business.check(scope.warehouse(), direction == Direction.IN ? "other_in" : "other_out",
				direction == Direction.IN);
		if (mobile) {
			business.checkMobile(scope.warehouse());
		}
		return row;
	}

	public void configured(Scope scope) {
		business.checkSpecialMovement(scope.warehouse());
	}

	public boolean mobileEnabled(Scope scope) {
		return mobileEnabled(snapshot(scope));
	}

	public boolean mobileEnabled(MdmWarehouseEntity row) {
		require(row.getStatus() != null &&
						(row.getIsMobile() == null || row.getIsMobile() == 0 || row.getIsMobile() == 1),
				"实际仓库状态或手机设置无效");
		return Boolean.TRUE.equals(row.getStatus()) && Integer.valueOf(1).equals(row.getIsMobile());
	}
}
