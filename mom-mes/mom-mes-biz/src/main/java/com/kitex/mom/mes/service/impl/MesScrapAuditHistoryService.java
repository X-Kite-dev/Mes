package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.dto.MesScrapAuditHistoryDTO.Event;
import com.kitex.mom.mes.dto.MesScrapAuditHistoryDTO.View;
import com.kitex.mom.mes.entity.MesScrapMaterialEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.mapper.MesScrapAuditEventMapper;
import com.kitex.mom.mes.mapper.MesScrapAuditEventMapper.Entry;
import com.kitex.mom.mes.mapper.MesScrapPhysicalReceiptMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/** 冻结手工制程报废的审核动作及对应数量。实物扣减凭证由现场处置域提供。 */
@Component
@RequiredArgsConstructor
class MesScrapAuditHistoryService {

	private static final String MANUAL = "MANUAL";
	private static final int MAX_EVENTS = 500;
	private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");
	private final MesScrapAuditEventMapper events;
	private final MesScrapPhysicalReceiptMapper physical;
	private final ObjectMapper json;

	static boolean applies(MesScrapMaterialEntity scrap) {
		return "制程报废".equals(scrap.getMaterialType())
				&& (MANUAL.equals(scrap.getSourceType())
					|| (scrap.getSourceType() == null && scrap.getSourceReference() == null));
	}

	static LocalDateTime now() {
		return LocalDateTime.now(BUSINESS_ZONE).truncatedTo(ChronoUnit.MICROS);
	}

	/** 审核与撤审应同步部署数据库原件保护，避免新审核出现无履历状态。 */
	void requireInstalled() {
		if (!events.installed()) {
			throw new CheckedException("请先安装手工制程报废审核原件章节");
		}
	}

	/** 对照原工单冻结版本校验单位。只有来源匹配时才采用原工程单位。 */
	Entry approval(MesScrapMaterialEntity scrap, MesTaskEntity task, int version, LocalDateTime occurredAt) {
		String unit = declared(scrap.getUnit());
		String engineering = engineeringUnit(task);
		if (engineering != null && unit != null && !engineering.equals(unit)) {
			throw new CheckedException("报废单位与原工单冻结工程单位不一致，请按原单位核对数量");
		}
		if (engineering != null) {
			unit = engineering;
		}
		scrap.setUnit(unit);
		return entry(scrap, version, "APPROVED", occurredAt, unit,
				engineering != null ? "ENGINEERING" : unit == null ? "MISSING" : "DECLARED", null);
	}

	/** 撤审沿原轮的量、单位和标签。旧审批只有可验证撤审动作，不生成历史正向原件。 */
	Entry withdrawal(MesScrapMaterialEntity scrap, LocalDateTime occurredAt) {
		if (physical.hasLink(scrap.getTenantId(), scrap.getFactoryCode(), scrap.getId())) {
			throw new CheckedException("原单已有实际报废凭证，请按原实物处置核对");
		}
		int version = Objects.requireNonNullElse(scrap.getAuditVersion(), 0);
		if (version <= 0) {
			throw new CheckedException("原单缺少有效审核轮次");
		}
		Entry original = events.approved(scrap.getTenantId(), scrap.getFactoryCode(), scrap.getId(), version);
		if (original == null) {
			String unit = declared(scrap.getUnit());
			return entry(scrap, version, "LEGACY_WITHDRAWN", occurredAt, unit,
					unit == null ? "MISSING" : "DECLARED", null);
		}
		if (!Objects.equals(original.taskId(), scrap.getSourceTaskId())
				|| original.quantity().compareTo(scrap.getQuantity()) != 0
				|| !Objects.equals(original.workOrder(), scrap.getWorkOrder())
				|| !Objects.equals(original.materialCode(), scrap.getMatCode())
				|| !Objects.equals(original.unit(), scrap.getUnit())
				|| !Objects.equals(original.reasonCode(), scrap.getScrapType())
				|| !Objects.equals(original.reason(), scrap.getScrapReason())) {
			throw new CheckedException("原单状态与已冻结审核不一致，须先核对原件");
		}
		return entry(scrap, version, "WITHDRAWN", occurredAt, original.unit(), original.unitBasis(), original.id());
	}

	/** 随已核对的原状态写入永久事件，影响行数错误会使整笔操作回滚。 */
	void append(Entry entry) {
		if (entry != null && events.append(entry) != 1) {
			throw new CheckedException("制程报废审核原件保存失败");
		}
	}

	/** 只读核原单。QMS 同步记录在对应原检验来源处查看。 */
	View view(MesScrapMaterialEntity scrap) {
		requireInstalled();
		List<Entry> history = applies(scrap) ? events.history(scrap.getTenantId(), scrap.getFactoryCode(), scrap.getId()) : List.of();
		if (history.size() > MAX_EVENTS) {
			throw new CheckedException("审核原件超过 500 条，请联系管理员按原账核对");
		}
		var items = history.stream().map(row -> new Event(row.id().toString(), row.auditVersion(), row.action(),
				row.actorId().toString(), row.actorAccount(), DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(row.occurredAt()),
				row.materialCode(), row.workOrder(), row.quantity().stripTrailingZeros().toPlainString(),
				row.unit(), row.unitBasis(), row.reasonCode(), row.reason(),
				row.originalEventId() == null ? null : row.originalEventId().toString())).toList();
		return new View(scrap.getTenantId().toString(), scrap.getFactoryCode(), scrap.getId().toString(),
				scrap.getAuditVersion(), scrap.getStatus(), scrap.getSourceType(), items);
	}

	private Entry entry(MesScrapMaterialEntity scrap, int version, String action, LocalDateTime occurredAt,
			String unit, String basis, Long originalId) {
		var reviewer = SecurityUtils.getUser();
		return new Entry(IdWorker.getId(), scrap.getTenantId(), scrap.getFactoryCode(), scrap.getId(), version,
				action, reviewer.getId(), reviewer.getUsername(), occurredAt, scrap.getSourceTaskId(),
				scrap.getWorkOrder(), scrap.getMatCode(), scrap.getQuantity(), unit, basis, scrap.getScrapType(),
				scrap.getScrapReason(), originalId);
	}

	private String declared(String unit) {
		return unit == null || unit.isBlank() ? null : unit.strip();
	}

	/** 旧工单没有冻结工程时保留单据声明；有快照但身份或指纹异常时提示治理。 */
	private String engineeringUnit(MesTaskEntity task) {
		if (task == null || task.getEngineeringReleaseId() == null) {
			return null;
		}
		String raw = task.getEngineeringBundleSnapshot();
		try {
			if (raw == null || !Objects.equals(task.getEngineeringContentHash(), HexFormat.of().formatHex(
					MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8))))) {
				throw new CheckedException("工单的冻结工程摘要待核");
			}
			var frozen = json.readTree(raw);
			var bom = frozen.path("bom");
			String unit = declared(bom.path("unit").textValue());
			if (!task.getTenantId().toString().equals(frozen.path("tenantId").asText())
					|| !Objects.equals(task.getFactoryCode(), frozen.path("factoryCode").textValue())
					|| !Objects.equals(task.getMatCode(), bom.path("productCode").textValue())
					|| unit == null || unit.length() > 50) {
				throw new CheckedException("工单的冻结工程物料或单位待核");
			}
			return unit;
		} catch (NoSuchAlgorithmException | JsonProcessingException invalid) {
			throw new CheckedException("工单的冻结工程内容无法读取", invalid);
		}
	}
}
