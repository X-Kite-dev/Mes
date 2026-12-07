package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.component.PermissionService;
import com.kitex.mom.mdm.feign.RemoteMaterialService;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.mapper.MesProduceTaskMapper;
import com.kitex.mom.mes.mapper.MesTaskMapper;
import com.kitex.mom.mes.util.MesFrozenExecutionGraph;
import com.kitex.mom.wms.dto.WmsMesOutsourceDTO.Source;
import com.kitex.mom.wms.dto.WmsSpecialMovementQuantity;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/** 从原下达工序核定仓库委外来源，使用当时冻结的 APS 节点、产品及下达量。 */
@Service
@RequiredArgsConstructor
class MesOutsourceOriginService {

	private static final Set<String> ACTIVE_TASK = Set.of("ISSUE", "DISPATCH", "PRODUCT");
	private static final Set<String> ACTIVE_OPERATION = Set.of("WAIT", "UN_RECEIVE", "RECEIVE", "PRODUCT", "PAUSE");
	private static final int MAX_SNAPSHOT_LENGTH = 1024 * 1024;
	private static final ObjectMapper JSON = new ObjectMapper()
			.enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
			.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
			.enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

	private final MesActualFactoryAccessService access;
	private final PermissionService permissions;
	private final MesTaskMapper tasks;
	private final MesProduceTaskMapper operations;
	private final RemoteMaterialService materials;
	private final MesPhysicalTransformCodec codec;

	/** WMS 使用精确主键发起。工序结束后历史仍可查，新的正式申请须有在执行的原工序。 */
	public Source authorize(String operationId, String warehouse) {
		var origin = authorizedOrigin(operationId, warehouse, "add");
		return origin.withUnit(currentUnit(origin));
	}

	/** WMS 实发前复核原工序仍可接收，沿原收货冻结的计量单位。 */
	public Source authorizeCustody(String operationId, String warehouse) {
		return authorizedOrigin(operationId, warehouse, "execute").source();
	}

	private Origin authorizedOrigin(String operationId, String warehouse, String permission) {
		String warehouseCode = codec.code(warehouse, "实际收发仓库", 100);
		require(!warehouseCode.contains("*") && !warehouseCode.contains("?"), "请选择实际收发仓库");
		String operationPermission = "wms_specialMovement_" + permission;
		require(permissions.hasPermission("wms_specialMovement_view", "wms_specialMovement_view_" + warehouseCode)
				&& permissions.hasPermission(operationPermission, operationPermission + "_" + warehouseCode),
				"当前岗位需要该仓库的特殊收发查看及办理权限");
		var scope = scope();
		long id = codec.id(operationId);
		var rows = operations.selectList(operations(scope).eq(MesProduceTaskEntity::getId, id).last("LIMIT 2"));
		require(rows.size() == 1, "当前工厂未找到唯一的委外来源工序");
		var origin = checked(scope, rows.get(0)).orElseThrow(() -> new CheckedException("原正式 APS 工序未采用委外资源"));
		require(origin.active(), "原工序已结束或原工单未下达，当前不能办理委外实物");
		return origin;
	}

	/** 终端按当前真实工序任务号进入，派工是否已建立与原委外资格独立。 */
	public Optional<Origin> byCode(String operationCode) {
		var scope = scope();
		String code = codec.code(operationCode, "实际工序任务号", 100);
		var rows = operations.selectList(operations(scope).eq(MesProduceTaskEntity::getCode, code).last("LIMIT 2"));
		require(rows.size() == 1, "当前工厂未找到唯一的工序任务");
		return checked(scope, rows.get(0));
	}

	/** 新来源的基本单位核 MDM 实际启用主档，已生成外协账读取当时 WMS 冻结的单位。 */
	public String currentUnit(Origin origin) {
		var source = origin.source();
		WmsSpecialMovementQuantity.read(source.quantity());
		var response = materials.getDetails(source.materialCode());
		var material = response == null ? null : response.getData();
		require(response != null && response.isOk() && material != null && Boolean.TRUE.equals(material.getStatus())
				&& Objects.equals(material.getTenantId(), codec.id(source.tenantId()))
				&& source.factoryCode().equals(material.getFactoryCode())
				&& source.materialCode().equals(material.getMaterialCode()), "无法核定本厂启用产品的原基本单位");
		return codec.code(material.getBasicUnit(), "产品基本单位", 100);
	}

	private Optional<Origin> checked(Scope scope, MesProduceTaskEntity operation) {
		String raw = operation.getApsOperationSnapshot();
		if (raw == null || raw.isBlank()) {
			return Optional.empty();
		}
		JsonNode snapshot = frozen(raw);
		if (!"OUTSOURCE".equals(snapshot.path("resourceType").asText())) {
			return Optional.empty();
		}
		var owners = tasks.selectList(new LambdaQueryWrapper<MesTaskEntity>()
				.eq(MesTaskEntity::getTenantId, scope.tenant()).eq(MesTaskEntity::getFactoryCode, scope.factory())
				.eq(MesTaskEntity::getCode, operation.getTaskCode()).last("LIMIT 2"));
		require(owners.size() == 1, "委外工序未唯一归属本厂原下达工单");
		var owner = owners.get(0);
		String node = codec.code(operation.getSourceRouteNodeCode(), "原路线稳定节点", 64);
		String product = codec.code(operation.getMatCode(), "原生产物料", 100);
		String apsOperation = Long.toString(codec.id(snapshot.path("id").asText()));
		var amount = quantity(snapshot.path("plannedQuantity"));
		var locked = snapshot.path("lockStatus");
		var blocked = snapshot.path("hardBlocked");
		// 锁定和阻断标志遵循原快照的布尔合同，与 WMS 登记时的数据库核验保持一致。
		require(MesFrozenExecutionGraph.NODE_EXECUTION_V1.equals(operation.getRouteExecutionSchemaVersion())
				&& "APS_BATCH".equals(owner.getResourceType()) && locked.isBoolean() && locked.booleanValue()
				&& (blocked.isMissingNode() || blocked.isNull() || (blocked.isBoolean() && !blocked.booleanValue()))
				&& node.equals(snapshot.path("sourceRouteNodeCode").asText())
				&& operation.getRouteCode() != null && !operation.getRouteCode().isBlank()
				&& operation.getRouteCode().equals(snapshot.path("processCode").asText())
				&& product.equals(snapshot.path("productCode").asText()) && product.equals(owner.getMatCode())
				&& owner.getProcessRouteId() != null && owner.getProcessRouteId() > 0
				&& owner.getProcessRouteId().equals(operation.getProcessRouteId())
				&& owner.getProcessRouteCode() != null && !owner.getProcessRouteCode().isBlank()
				&& owner.getProcessRouteCode().equals(snapshot.path("routeCode").asText())
				&& owner.getApsBatchId() != null && owner.getApsBatchId() > 0
				&& owner.getApsTaskId() != null && owner.getApsTaskId() > 0
				&& owner.getApsBatchId().toString().equals(snapshot.path("schedulingBatchId").asText())
				&& owner.getApsTaskId().toString().equals(snapshot.path("taskId").asText())
				&& owner.getNoticeNum() != null && amount.compareTo(owner.getNoticeNum()) == 0
				&& operation.getNoticeNum() != null && amount.compareTo(operation.getNoticeNum()) == 0,
				"原 APS 委外快照、实际工序与生产工单归属或下达量不一致");
		var source = new Source(Long.toString(scope.tenant()), scope.factory(), operation.getId().toString(),
				owner.getId().toString(), operation.getCode(), owner.getCode(), node, apsOperation, product,
				operation.getMatName(), null, amount.toPlainString(), "MES-OUTSOURCE:" + operation.getId());
		boolean active = ACTIVE_TASK.contains(Objects.toString(owner.getStatus(), ""))
				&& ACTIVE_OPERATION.contains(Objects.toString(operation.getStatus(), ""));
		return Optional.of(new Origin(source, active));
	}

	private JsonNode frozen(String text) {
		require(text.length() <= MAX_SNAPSHOT_LENGTH, "原 APS 工序快照超出可核对范围");
		try {
			var json = JSON.readTree(text);
			require(json != null && json.isObject(), "原 APS 工序快照不是结构化对象");
			return json;
		}
		catch (IOException exception) {
			throw new CheckedException("原 APS 工序快照无法完整读取");
		}
	}

	/** 与 WMS 存储精度一致，只接受不会被四舍五入或超范围的实际下达量。 */
	private BigDecimal quantity(JsonNode value) {
		require(value.isNumber() || (value.isTextual() && value.asText().matches("[0-9]{1,20}(\\.[0-9]{1,8})?")),
				"委外原下达量无法按精确基本单位核对");
		var original = value.isNumber() ? value.decimalValue() : new BigDecimal(value.asText());
		var parsed = original.stripTrailingZeros();
		require(parsed.signum() > 0 && parsed.scale() <= 8 && parsed.precision() - (long) parsed.scale() <= 20,
				"委外工序原下达量须为范围内的精确正数");
		return parsed;
	}

	private LambdaQueryWrapper<MesProduceTaskEntity> operations(Scope scope) {
		return new LambdaQueryWrapper<MesProduceTaskEntity>().eq(MesProduceTaskEntity::getTenantId, scope.tenant())
				.eq(MesProduceTaskEntity::getFactoryCode, scope.factory());
	}

	private Scope scope() {
		String factory = access.require("read");
		Long tenant = TenantContextHolder.getTenantId();
		require(tenant != null && tenant > 0, "委外来源缺少实际组织");
		return new Scope(tenant, factory);
	}

	record Origin(Source source, boolean active) {

		/** 通用原工序依据与实际发起或历史仓库冻结单位组合。 */
		Source withUnit(String unit) {
			return new Source(source.tenantId(), source.factoryCode(), source.operationId(), source.taskId(),
					source.operationCode(), source.taskCode(), source.routeNodeCode(), source.apsOperationId(),
					source.materialCode(), source.materialName(), unit, source.quantity(), source.reference());
		}
	}

	private record Scope(long tenant, String factory) {
	}
}
