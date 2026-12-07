package com.kitex.mom.mes.extension;

import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.enums.ReportModeEnum;
import com.kitex.mom.mes.mapper.MesComponentAssemblyMapper;
import com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/**
 * 对已冻结组件槽位的单件报工校验必装件，并在实际耗料前固定本报告使用的实物来源。
 * 业务装卸及查询由装配服务办理，本扩展复用原报工事务。
 */
@Component
@RequiredArgsConstructor
public class MesComponentAssemblyReportExtension implements MesReportExtension {

	private final MesComponentAssemblyMapper mapper;

	private final MesPhysicalTransformCodec codec;

	@Override
	public String code() {
		return "COMPONENT_ASSEMBLY";
	}

	@Override
	public boolean supports(MesReportExtensionContext context) {
		return context.isAssemblySlotsConfigured();
	}

	/** {@inheritDoc} */
	@Override
	public void validate(MesReportExtensionContext context) {
		require(context.getReportMode() == ReportModeEnum.ONE_CODE && "NORMAL".equals(context.getExecutionKind())
				&& context.getQuantity() != null && context.getQuantity().compareTo(BigDecimal.ONE) == 0,
				"冻结装配槽位只允许原路线的正常单件报工");
		require(!context.isManualMaterialSelection(), "装配用料须从该总成的实际槽位取得，请移除另选用料");
		require(Boolean.TRUE.equals(mapper.ready()), "组件装配原账保护未就绪，请核对数据库升级");

		String identifier = codec.code(context.getCanonicalIdentifier(), "总成规范码", 200);
		String raw = mapper.state(TenantContextHolder.getTenantId(), context.getFactoryCode(),
				context.getArrangeId(), identifier);
		require(raw != null, "当前派工的冻结装配槽位无法读取");
		var state = codec.objectDocument(raw, 256 * 1024);
		var slots = state.path("slots");
		require(slots.isArray() && !slots.isEmpty(), "当前派工缺少冻结装配槽位");
		List<String> missing = new ArrayList<>();
		for (var slot : slots) {
			require(slot.path("required").isBoolean() && slot.path("slotCode").isTextual(),
					"装配槽位证据不完整，须核对派工冻结版");
			if (slot.path("required").booleanValue() && !slot.path("current").isObject()) {
				missing.add(slot.path("slotCode").textValue());
			}
		}
		require(missing.isEmpty(), "总成尚未装齐必装组件：" + String.join("、", missing));
	}

	/** {@inheritDoc} */
	@Override
	public Map<String, Object> evidence(MesReportExtensionContext context) {
		return Map.of("arrangeId", context.getArrangeId().toString(), "parentSerial", context.getCanonicalIdentifier());
	}

	/** {@inheritDoc} */
	@Override
	public void afterPersist(MesReportExtensionContext context, MesTaskReportEntity report) {
		require(Boolean.TRUE.equals(mapper.bindReport(TenantContextHolder.getTenantId(), context.getFactoryCode(),
				context.getArrangeId(), context.getCanonicalIdentifier(), report.getId())),
				"总成和组件的实际耗料关联未建立，整次报工回滚");
	}
}
