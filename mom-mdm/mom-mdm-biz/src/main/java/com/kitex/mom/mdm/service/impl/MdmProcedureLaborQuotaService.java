package com.kitex.mom.mdm.service.impl;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mdm.agent.service.MdmAgentActualScopeAccess;
import com.kitex.mom.mdm.dto.MdmProcedureLaborQuotaDTO;
import com.kitex.mom.mdm.enums.FactoryModelPermissionEnum;
import com.kitex.mom.mdm.mapper.MdmProcedureLaborQuotaMapper;
import com.kitex.mom.mdm.mapper.MdmRouteEngineeringSourceMapper;
import com.kitex.mom.mdm.support.MdmProcedureLaborQuota;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** 维护实际工厂原工序的人工定额，工程发布仍走现有预检、提交和异人批准。 */
@Service
@RequiredArgsConstructor
public class MdmProcedureLaborQuotaService {

	private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
	private static final Pattern DECIMAL = Pattern.compile("[0-9]+(?:\\.[0-9]+)?");
	private static final Set<String> SCHEDULING_DAY_UNITS = Set.of("D", "DAY", "DAYS", "天");
	private static final StandardPair BATCH = new StandardPair("activityBasicBatch", "batchUnit");
	private static final List<StandardPair> STANDARD_FIELDS = List.of(BATCH,
			new StandardPair("setupTime", "setupTimeUnit"), new StandardPair("manualProcessingTime", "manualProcessingTimeUnit"),
			new StandardPair("machineProcessingTime", "machineProcessingTimeUnit"),
			new StandardPair("disassemblyTime", "disassemblyTimeUnit"));

	private final MdmProcedureLaborQuotaMapper quotas;
	private final MdmRouteEngineeringSourceMapper sources;
	private final MdmAgentActualScopeAccess factoryAccess;

	/** 在同一快照读回原工序的定额。尚未升级的数据库仅返回不可维护状态。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public View read(Long procedureId) {
		Org org = access(FactoryModelPermissionEnum.READ);
		currentStandard(org, procedureId, false);
		boolean available = sources.laborQuotaInstalled();
		return new View(available, available ? sources.laborQuota(org.tenant(), org.factory(), procedureId) : null);
	}

	/** 锁住工程发布采集的同一行后，核验并完整替换或停用该工序的当前定额。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public View save(Long procedureId, Command command) {
		Org org = access(FactoryModelPermissionEnum.WRITE);
		MdmProcedureLaborQuotaDTO quota = requestedQuota(command.quota());
		String raw = currentStandard(org, procedureId, true);
		if (!sources.laborQuotaInstalled()) {
			throw new CheckedException("当前数据库尚未安装工序人工定额维护");
		}
		if (quota == null) {
			quotas.clear(org.tenant(), org.factory(), procedureId);
		}
		else {
			MdmProcedureLaborQuota.validate(quota, decodeStandard(raw));
			if (quotas.save(org.tenant(), org.factory(), procedureId, quota) != 1) {
				throw new CheckedException("工序人工定额保存失败，请刷新后核对");
			}
		}
		return new View(true, quota);
	}

	/** 在原工序锁内维护明确提交的原工时字段，先以合并后的原值重核当前已配置的定额。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public boolean saveStandard(Long procedureId, JsonNode command) {
		Org org = access(FactoryModelPermissionEnum.WRITE);
		Map<String, Object> changes = requestedStandard(command);
		ObjectNode candidate = decodeStandard(currentStandard(org, procedureId, true));
		changes.forEach((field, value) -> candidate.set(field, JSON.valueToTree(value)));
		if (sources.laborQuotaInstalled()) {
			var quota = sources.laborQuota(org.tenant(), org.factory(), procedureId);
			if (quota != null) {
				MdmProcedureLaborQuota.validate(quota, candidate);
			}
		}
		if (quotas.updateStandard(org.tenant(), org.factory(), procedureId, org.account(), changes) != 1) {
			throw new CheckedException("工序标准工时保存失败，请刷新后核对");
		}
		// 老库字段精度可能不同。读回本次写入，禁止数据库舍入成为新的工程原值。
		ObjectNode stored = decodeStandard(currentStandard(org, procedureId, false));
		if (!changes.keySet().stream().allMatch(field -> sameValue(stored.get(field), candidate.get(field)))) {
			throw new CheckedException("所填工时超出当前数据库可原样保存的精度，请调整后重试");
		}
		return true;
	}

	/** 从实际登录用户及当前工厂核对直接工厂授权，菜单编辑权不代表实际工厂写权。 */
	private Org access(FactoryModelPermissionEnum required) {
		String factory = FactoryContextHolder.getFactoryCode();
		factoryAccess.require(factory, required.getCode());
		Long tenant = TenantContextHolder.getTenantId();
		String actor = SecurityUtils.getUser().getUsername();
		if (tenant == null || tenant <= 0) {
			throw new CheckedException("当前租户无法关联原工序");
		}
		if (required == FactoryModelPermissionEnum.WRITE && (actor == null || actor.isBlank() || actor.length() > 100)) {
			throw new CheckedException("实名用户名缺失或超过100字符，请联系管理员修复账户");
		}
		return new Org(tenant, factory, actor);
	}

	private String currentStandard(Org org, Long procedureId, boolean lock) {
		if (procedureId == null || procedureId <= 0) {
			throw new CheckedException("请提供原工序主键");
		}
		String raw = quotas.currentStandard(org.tenant(), org.factory(), procedureId, lock);
		if (raw == null) {
			throw new CheckedException("当前工厂原工序不存在或来源不唯一");
		}
		return raw;
	}

	private ObjectNode decodeStandard(String raw) {
		try {
			if (JSON.readTree(raw) instanceof ObjectNode source) {
				return source;
			}
		}
		catch (JsonProcessingException failure) {
			throw new CheckedException("原工序工时数据无法核对", failure);
		}
		throw new CheckedException("原工序工时数据无法核对");
	}

	/** API 可省略两个准备字段，入库及发布统一采用原始精确整数和明确空值。 */
	private MdmProcedureLaborQuotaDTO requestedQuota(JsonNode requested) {
		if (requested == null || requested.isNull()) {
			return null;
		}
		if (!(requested instanceof ObjectNode)) {
			throw new CheckedException("请提供人工定额对象或明确停用");
		}
		ObjectNode normalized = requested.deepCopy();
		if (!normalized.has("setupPeople")) {
			normalized.putNull("setupPeople");
		}
		if (!normalized.has("setupRule")) {
			normalized.putNull("setupRule");
		}
		return MdmProcedureLaborQuota.read(JSON.createObjectNode().set("laborQuota", normalized));
	}

	/** 工时与单位按组合维护，省略保留、两项均为空清除。旧数据不会因本次维护被补零或重新换算。 */
	private Map<String, Object> requestedStandard(JsonNode command) {
		if (command == null || !command.isObject() || command.isEmpty()) {
			throw new CheckedException("请填写至少一组工时及单位");
		}
		Map<String, Object> changes = new LinkedHashMap<>();
		for (StandardPair pair : STANDARD_FIELDS) {
			JsonNode value = command.path(pair.amount());
			JsonNode unit = command.path(pair.unit());
			if (value.isMissingNode() && unit.isMissingNode()) {
				continue;
			}
			if (value.isNull() && unit.isNull()) {
				changes.put(pair.amount(), null);
				changes.put(pair.unit(), null);
				continue;
			}
			if (!value.isTextual() || value.textValue().length() > 64 || !DECIMAL.matcher(value.textValue()).matches()
					|| !unit.isTextual() || unit.textValue().isBlank() || unit.textValue().length() > 100) {
				throw new CheckedException("工时或批量须填写非负十进制原值和对应单位，清除时两项同时留空");
			}
			BigDecimal amount = new BigDecimal(value.textValue());
			String unitCode = unit.textValue().strip();
			if (BATCH.equals(pair) && amount.signum() <= 0) {
				throw new CheckedException("活动基本批量必须大于零");
			}
			// 保留 APS 已支持的原工作日单位。用于人秒定额的准备和加工仍须有可直接换算的单位。
			if (!BATCH.equals(pair) && MdmProcedureLaborQuota.seconds(amount, unitCode) == null
					&& !SCHEDULING_DAY_UNITS.contains(unitCode.toUpperCase(Locale.ROOT))) {
				throw new CheckedException("工时单位须明确为秒、分钟、小时或工作日");
			}
			changes.put(pair.amount(), amount);
			changes.put(pair.unit(), unitCode);
		}
		if (changes.size() != command.size()) {
			throw new CheckedException("工时维护包含不支持的字段");
		}
		return changes;
	}

	private boolean sameValue(JsonNode stored, JsonNode requested) {
		if (stored.isNumber() && requested.isNumber()) {
			return stored.decimalValue().compareTo(requested.decimalValue()) == 0;
		}
		return stored.equals(requested);
	}

	/** @param quota 完整定额，显式 null 表示停用，遗漏字段不能隐式停用 */
	public record Command(@JsonProperty(value = "quota", required = true) JsonNode quota) {
	}

	/**
	 * @param available 当前数据库是否已安装人工定额能力
	 * @param quota 当前原工序定额，未配置时为空
	 */
	@JsonInclude(JsonInclude.Include.ALWAYS)
	public record View(boolean available, MdmProcedureLaborQuotaDTO quota) {
	}

	private record StandardPair(String amount, String unit) {
	}

	private record Org(Long tenant, String factory, String account) {
	}
}
