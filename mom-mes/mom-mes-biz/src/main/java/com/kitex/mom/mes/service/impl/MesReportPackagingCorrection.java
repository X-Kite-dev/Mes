package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.mom.mes.dto.MesReportReverseRequestDTO.PackedBox;
import com.kitex.mom.mes.dto.MesReportReverseRequestDTO.PackingBalance;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.entity.MesWrapRecordEntity;
import com.kitex.mom.mes.enums.MesWrapRecordStatusEnum;
import com.kitex.mom.mes.enums.ReportModeEnum;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;

/** 报工纠正的包装依据，供申请取证和实际扣减使用同一份规则。 */
final class MesReportPackagingCorrection {

	private MesReportPackagingCorrection() {
	}

	/** 按原报工确定扣减对象。历史报工未留模式时沿用派工模式及旧工序类型。 */
	static ReportModeEnum mode(MesTaskReportEntity report, MesTaskArrangeEntity arrange) {
		String originalMode = report.getReportMode();
		if (originalMode != null && !originalMode.isBlank()) {
			return ReportModeEnum.fromCode(originalMode);
		}
		return ReportModeEnum.fromCodes(arrange.getReportMode(), arrange.getRouteType());
	}

	/** 只读取该组织的原报工关联行，按同一顺序取证和加锁。 */
	static LambdaQueryWrapper<MesWrapRecordEntity> contents(MesTaskReportEntity report) {
		return new LambdaQueryWrapper<MesWrapRecordEntity>()
				.eq(MesWrapRecordEntity::getTenantId, report.getTenantId())
				.eq(MesWrapRecordEntity::getFactoryCode, report.getFactoryCode())
				.eq(MesWrapRecordEntity::getReportId, report.getId())
				.orderByAsc(MesWrapRecordEntity::getId);
	}

	/** 同厂内还需核对实际生产来源，历史重组子行保留来源派工与原标识。 */
	static boolean matchesProduction(MesTaskReportEntity report, MesWrapRecordEntity row) {
		return Objects.equals(report.getTaskCode(), row.getTaskCode())
				&& Objects.equals(report.getProduceTaskCode(), row.getProcedureTaskCode())
				&& Objects.equals(report.getArrangeCode(), row.getArrangeCode())
				&& Objects.equals(report.getTransferCode(), row.getTransferCode());
	}

	/**
	 * 读取当前箱内、待封和拆出余额。重组子行承接移出的数量，父行只计算仍可用的余量。
	 * 查询超过取证上限、状态不明或三项合计与有效报工不符时，不显示任何推算数量。
	 */
	static PackingBalance currentPacking(MesTaskReportEntity report, List<MesWrapRecordEntity> rows,
			ReportModeEnum mode, String effective) {
		if (rows.isEmpty()) {
			if (mode != null && mode.isPackaging()) {
				return new PackingBalance(null, null, null, "缺少原报工的包装内容");
			}
			return null;
		}
		if (rows.size() > 1000 || effective == null) {
			return new PackingBalance(null, null, null, "包装明细或有效报工量待核");
		}
		var byBox = new TreeMap<String, BigDecimal>();
		BigDecimal packed = BigDecimal.ZERO;
		BigDecimal staged = BigDecimal.ZERO;
		BigDecimal unpacked = BigDecimal.ZERO;
		for (MesWrapRecordEntity row : rows) {
			BigDecimal quantity = row.getQuantity();
			BigDecimal available = row.getAvailableQuantity();
			if (!matchesProduction(report, row) || quantity == null || quantity.signum() <= 0 || available == null
					|| available.signum() < 0 || available.compareTo(quantity) > 0) {
				return new PackingBalance(null, null, null, "包装来源或内容数量待核");
			}
			String state = Objects.toString(row.getPackingStatus(), "");
			if ("UNPACKED".equals(state) || "PARTIAL".equals(state)) {
				if (row.getWrapCode() == null || row.getWrapCode().isBlank()) {
					return new PackingBalance(null, null, null, "拆出行缺少原箱码");
				}
				unpacked = unpacked.add(available);
				continue;
			}
			if (available.signum() != 0) {
				return new PackingBalance(null, null, null, "包装状态与拆出余额不符");
			}
			switch (state) {
				case "PACKED" -> {
					if (row.getWrapCode() == null || row.getWrapCode().isBlank()) {
						return new PackingBalance(null, null, null, "封箱行缺少箱码");
					}
					byBox.merge(row.getWrapCode(), quantity, BigDecimal::add);
					packed = packed.add(quantity);
				}
				case "STAGED" -> staged = staged.add(quantity);
				case "MOVED", "REVERSED" -> {
					// 已全部移出或撤回，本行没有当前实物。
				}
				default -> {
					return new PackingBalance(null, null, null, "存在未识别的包装状态");
				}
			}
		}
		if (!hasOriginalContents(report.getReportNum(), rows)) {
			return new PackingBalance(null, null, null, "原包装数量或重组来源待核");
		}
		if (packed.add(staged).add(unpacked).compareTo(new BigDecimal(effective)) != 0) {
			return new PackingBalance(null, null, null, "当前箱内、待封和拆出合计与有效报工量不符");
		}
		return new PackingBalance(packed.stripTrailingZeros().toPlainString(), staged.stripTrailingZeros().toPlainString(),
				unpacked.stripTrailingZeros().toPlainString(), null, byBox.entrySet().stream()
						.map(box -> new PackedBox(box.getKey(), box.getValue().stripTrailingZeros().toPlainString()))
						.toList());
	}

	/** 从原装箱行遍历重组子行。孤行、环或同一父行移出的数量超过可用实物时，当前分布待核。 */
	private static boolean hasOriginalContents(BigDecimal original, List<MesWrapRecordEntity> rows) {
		var children = new HashMap<Long, List<MesWrapRecordEntity>>();
		var queue = new ArrayDeque<MesWrapRecordEntity>();
		BigDecimal initial = BigDecimal.ZERO;
		for (MesWrapRecordEntity row : rows) {
			if (row.getSourceRecordId() == null) {
				initial = initial.add(row.getQuantity());
				queue.add(row);
			} else {
				children.computeIfAbsent(row.getSourceRecordId(), ignored -> new ArrayList<>()).add(row);
			}
		}
		if (original == null || original.compareTo(initial) != 0) {
			return false;
		}
		int visited = 0;
		while (!queue.isEmpty()) {
			MesWrapRecordEntity parent = queue.remove();
			visited++;
			var moved = children.getOrDefault(parent.getId(), List.of());
			if (!moved.isEmpty()) {
				String state = parent.getPackingStatus();
				if (!"MOVED".equals(state) && !"PARTIAL".equals(state) && !"REVERSED".equals(state)) {
					return false;
				}
				BigDecimal movedQuantity = moved.stream().map(MesWrapRecordEntity::getQuantity)
						.reduce(BigDecimal.ZERO, BigDecimal::add);
				if (movedQuantity.add(parent.getAvailableQuantity()).compareTo(parent.getQuantity()) > 0) {
					return false;
				}
				queue.addAll(moved);
			}
		}
		return visited == rows.size();
	}

	/** 返回不能部分纠正的具体原因。未重组的拆出余量必须与原报工当前有效量逐件相符。 */
	static String partialBlocker(MesTaskReportEntity report, List<MesWrapRecordEntity> rows) {
		if (rows.isEmpty()) {
			return "本厂未找到该报工的原包装内容，请核对原箱";
		}
		if (rows.size() != 1) {
			return "该报工关联多条包装内容，请核对拆箱和重组记录";
		}
		MesWrapRecordEntity row = rows.get(0);
		if (row.getSourceRecordId() != null) {
			return "该行来自重组包装，请核对原箱的内容记录";
		}
		if (!matchesProduction(report, row)) {
			return "包装内容与原报工的工单、工序、派工或标识不一致";
		}
		String status = row.getPackingStatus();
		if (MesWrapRecordStatusEnum.PACKED.name().equals(status)) {
			return "包装仍处于封箱状态，请先拆箱核对实物";
		}
		if (!MesWrapRecordStatusEnum.UNPACKED.name().equals(status)
				&& !MesWrapRecordStatusEnum.PARTIAL.name().equals(status)) {
			return "包装内容尚未拆出、已移动或已失效，不能部分纠正";
		}
		BigDecimal available = row.getAvailableQuantity();
		BigDecimal effective = report.getEffectiveReportNum();
		BigDecimal corrected = report.getCorrectedReportNum();
		if (row.getWrapCode() == null || row.getWrapCode().isBlank()
				|| report.getTransferCode() == null || report.getTransferCode().isBlank()) {
			return "拆出内容缺少原箱码或报工标识，请核对初封记录";
		}
		if (row.getQuantity() == null || report.getReportNum() == null
				|| row.getQuantity().compareTo(report.getReportNum()) != 0
				|| available == null || effective == null || available.compareTo(effective) != 0
				|| corrected == null || corrected.signum() < 0
				|| effective.add(corrected).compareTo(row.getQuantity()) != 0) {
			return "原包装数量或拆出可用量与报工数量不符，请核对原箱和已纠正数量";
		}
		return null;
	}
}
