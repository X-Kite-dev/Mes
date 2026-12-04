package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.dto.MesReportTravelerDTO;
import com.kitex.mom.mes.dto.MesTravelerPassBalanceDTO;
import com.kitex.mom.mes.entity.MesStationPassRecordEntity;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.mapper.MesStationPassRecordMapper;
import com.kitex.mom.mes.mapper.MesTaskArrangeMapper;
import com.kitex.mom.mes.mapper.MesTaskReportMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 在原工单上核对普通流转卡过站凭证及后续放行、报工和不良的数量变化。 */
@Service
@RequiredArgsConstructor
public class MesTravelerPassHistoryService {
	private final MesActualFactoryAccessService factoryAccess;
	private final MesStationPassRecordMapper passes;
	private final MesTaskArrangeMapper arrangements;
	private final MesTaskReportMapper reports;
	private final MesExecutionNodeReader nodes;
	private final MesTravelerQuantityService quantities;
	private final ObjectMapper json;

	/** 按原工单精确分页，只读本组织成功的普通流转卡过站；可按规范卡码缩小范围。 */
	public IPage<MesStationPassRecordEntity> page(String taskCode, String card, long current, long size) {
		if (current < 1 || current > Integer.MAX_VALUE || size < 1 || size > 100) {
			throw new CheckedException("流转卡履历分页超出范围");
		}
		var query = inOrder(taskCode)
				.select(MesStationPassRecordEntity::getId, MesStationPassRecordEntity::getReportId,
						MesStationPassRecordEntity::getTenantId, MesStationPassRecordEntity::getFactoryCode,
						MesStationPassRecordEntity::getTaskCode, MesStationPassRecordEntity::getTransferCode,
						MesStationPassRecordEntity::getProduceTaskCode, MesStationPassRecordEntity::getRouteName,
						MesStationPassRecordEntity::getArrangeCode, MesStationPassRecordEntity::getPassQuantity,
						MesStationPassRecordEntity::getCheckedTime)
				.eq(card != null && !card.isBlank(), MesStationPassRecordEntity::getTransferCode, card)
				.orderByDesc(MesStationPassRecordEntity::getCheckedTime, MesStationPassRecordEntity::getId);
		return passes.selectPage(new Page<>(current, size), query);
	}

	/** 按原过站主键、原工单和当前组织读取。使用同一数据库快照避免把两次质检同步的读数拼在一起。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public MesTravelerPassBalanceDTO balance(String taskCode, Long passId) {
		var pass = passes.selectOne(inOrder(taskCode).eq(MesStationPassRecordEntity::getId, passId));
		if (pass == null || pass.getReportId() == null || pass.getPassQuantity() == null) {
			throw new CheckedException("当前工单未找到完整的流转卡过站原件");
		}
		var result = new MesTravelerPassBalanceDTO()
				.setPassId(pass.getId().toString())
				.setReportId(pass.getReportId().toString())
				.setTaskCode(taskCode)
				.setTransferCode(pass.getTransferCode())
				.setProduceTaskCode(pass.getProduceTaskCode())
				.setPassedQuantity(decimal(pass.getPassQuantity()));
		readSnapshot(pass.getValidationSnapshot(), result);
		try {
			readCurrent(pass, result);
		} catch (CheckedException error) {
			// 当前来源有歧义时仍可查成功过站原件，不能据此将未核实的余额填写为零。
			result.setBalanceNote(error.getMessage());
		}
		return result;
	}

	/** 原接单及末序由计划入口核实。用成功过站原件作时间锚，排除后来补报及其他卡的流水。 */
	MesReportTravelerDTO forReport(MesTaskEntity task, Long operationId, MesTaskReportEntity report, Long beforePassId) {
		var originals = tracePasses(task.getTenantId(), task.getFactoryCode(), task.getCode())
				.eq(MesStationPassRecordEntity::getReportId, report.getId()).last("LIMIT 2");
		var found = passes.selectList(originals);
		var original = found.size() == 1 && matches(found.get(0), report) ? found.get(0) : null;
		// 早期报工可能没有保存模式；只有成功过站本身能证明它确实使用了流转卡。
		if (original == null && (report.getReportMode() == null || report.getReportMode().isBlank())) {
			throw new CheckedException("历史报工未记模式，未找到可核实的流转卡原件");
		}
		String note = null;
		if (original == null) {
			note = "未能唯一核实本笔报工的流转卡过站原件";
		} else if (original.getCheckedTime() == null) {
			note = "原过站未记时刻，无法排列此前的交班履历";
		}
		if (note != null && beforePassId != null) {
			throw new CheckedException("原过站已无法核对，请重新打开本笔报工");
		}
		var rows = note == null ? previousPasses(original, beforePassId) : List.<MesStationPassRecordEntity>of();
		var page = rows.stream().limit(20).toList();
		return new MesReportTravelerDTO(task.getTenantId().toString(), task.getFactoryCode(), task.getId().toString(),
				task.getCode(), task.getSourceRequestId(), operationId.toString(), report.getId().toString(),
				report.getTransferCode(), report.getSubmittedIdentifier(), Objects.toString(report.getTimingAcceptedAt(), null),
				report.getTimingEvidenceJson(), original == null ? null : passView(original, report),
				previousViews(task, page),
				rows.size() > page.size() ? page.get(page.size() - 1).getId().toString() : null, note);
	}

	/** 游标本身须属于同一卡且严格早于原过站，按判定时刻、主键续读。 */
	private List<MesStationPassRecordEntity> previousPasses(MesStationPassRecordEntity original, Long beforePassId) {
		var cursor = original;
		if (beforePassId != null) {
			cursor = passes.selectOne(earlierThan(original).eq(MesStationPassRecordEntity::getId, beforePassId));
			if (cursor == null) {
				throw new CheckedException("续页过站不属于本笔报工此前的同卡履历");
			}
		}
		return passes.selectList(earlierThan(cursor)
				.orderByDesc(MesStationPassRecordEntity::getCheckedTime, MesStationPassRecordEntity::getId)
				.last("LIMIT 21"));
	}

	/** 一次查回本页原报工的单位，缺少对应报工时仍可看过站原件。 */
	private List<MesReportTravelerDTO.Pass> previousViews(MesTaskEntity task, List<MesStationPassRecordEntity> page) {
		var ids = page.stream().map(MesStationPassRecordEntity::getReportId).filter(Objects::nonNull).distinct().toList();
		Map<Long, MesTaskReportEntity> byId = new HashMap<>();
		if (!ids.isEmpty()) {
			var originals = reports.selectList(new LambdaQueryWrapper<MesTaskReportEntity>()
					.select(MesTaskReportEntity::getId, MesTaskReportEntity::getProduceTaskCode, MesTaskReportEntity::getArrangeCode,
							MesTaskReportEntity::getTransferCode, MesTaskReportEntity::getReportNum, MesTaskReportEntity::getReportUnit)
					.eq(MesTaskReportEntity::getTenantId, task.getTenantId())
					.eq(MesTaskReportEntity::getFactoryCode, task.getFactoryCode())
					.eq(MesTaskReportEntity::getTaskCode, task.getCode())
					.isNull(MesTaskReportEntity::getRouteReturnId)
					.in(MesTaskReportEntity::getId, ids));
			for (var original : originals) {
				byId.put(original.getId(), original);
			}
		}
		return page.stream().map(row -> passView(row, byId.get(row.getReportId()))).toList();
	}

	private LambdaQueryWrapper<MesStationPassRecordEntity> tracePasses(Long tenant, String factory, String taskCode) {
		return ordinaryPasses(tenant, factory, taskCode)
				.select(MesStationPassRecordEntity::getId, MesStationPassRecordEntity::getTenantId,
						MesStationPassRecordEntity::getFactoryCode, MesStationPassRecordEntity::getTaskCode,
						MesStationPassRecordEntity::getTransferCode, MesStationPassRecordEntity::getReportId,
						MesStationPassRecordEntity::getProduceTaskCode, MesStationPassRecordEntity::getArrangeCode,
						MesStationPassRecordEntity::getRouteName, MesStationPassRecordEntity::getPassQuantity,
						MesStationPassRecordEntity::getCheckedTime, MesStationPassRecordEntity::getWorksiteCode,
						MesStationPassRecordEntity::getOperatorName, MesStationPassRecordEntity::getOperatorCode,
						MesStationPassRecordEntity::getValidationSnapshot);
	}

	private LambdaQueryWrapper<MesStationPassRecordEntity> earlierThan(MesStationPassRecordEntity cursor) {
		return tracePasses(cursor.getTenantId(), cursor.getFactoryCode(), cursor.getTaskCode())
				.eq(MesStationPassRecordEntity::getTransferCode, cursor.getTransferCode())
				.and(w -> w.lt(MesStationPassRecordEntity::getCheckedTime, cursor.getCheckedTime())
						.or(same -> same.eq(MesStationPassRecordEntity::getCheckedTime, cursor.getCheckedTime())
								.lt(MesStationPassRecordEntity::getId, cursor.getId())));
	}

	/** 原派工、实际工序、规范卡及原量一致才使用该报工的单位。纠正后的有效量另在报工页显示。 */
	private static boolean matches(MesStationPassRecordEntity pass, MesTaskReportEntity report) {
		return report != null && pass.getTransferCode() != null && !pass.getTransferCode().isBlank()
				&& Objects.equals(pass.getTransferCode(), report.getTransferCode())
				&& pass.getArrangeCode() != null && pass.getArrangeCode().equals(report.getArrangeCode())
				&& Objects.equals(pass.getProduceTaskCode(), report.getProduceTaskCode())
				&& pass.getPassQuantity() != null && report.getReportNum() != null
				&& pass.getPassQuantity().compareTo(report.getReportNum()) == 0;
	}

	private MesReportTravelerDTO.Pass passView(MesStationPassRecordEntity pass, MesTaskReportEntity report) {
		var snapshot = new MesTravelerPassBalanceDTO();
		String snapshotNote = null;
		try {
			readSnapshot(pass.getValidationSnapshot(), snapshot);
		} catch (CheckedException invalidSnapshot) {
			snapshotNote = invalidSnapshot.getMessage();
		}
		String operator = pass.getOperatorName();
		return new MesReportTravelerDTO.Pass(pass.getId().toString(), Objects.toString(pass.getReportId(), null),
				pass.getProduceTaskCode(), pass.getRouteName(), pass.getArrangeCode(),
				snapshot.getReportedShiftCode(), snapshot.getReportedShiftName(),
				operator == null || operator.isBlank() ? pass.getOperatorCode() : operator, pass.getWorksiteCode(),
				Objects.toString(pass.getCheckedTime(), null), pass.getPassQuantity() == null ? null : decimal(pass.getPassQuantity()),
				matches(pass, report) ? report.getReportUnit() : null, snapshotNote);
	}

	private LambdaQueryWrapper<MesStationPassRecordEntity> inOrder(String taskCode) {
		String factory = factoryAccess.require("read");
		Long tenant = TenantContextHolder.getTenantId();
		if (tenant == null || taskCode == null || taskCode.isBlank()) {
			throw new CheckedException("请选择当前组织的生产工单");
		}
		return ordinaryPasses(tenant, factory, taskCode);
	}

	private LambdaQueryWrapper<MesStationPassRecordEntity> ordinaryPasses(Long tenant, String factory, String taskCode) {
		return new LambdaQueryWrapper<MesStationPassRecordEntity>()
				.eq(MesStationPassRecordEntity::getTenantId, tenant)
				.eq(MesStationPassRecordEntity::getFactoryCode, factory)
				.eq(MesStationPassRecordEntity::getTaskCode, taskCode)
				.eq(MesStationPassRecordEntity::getResult, "PASSED")
				.eq(MesStationPassRecordEntity::getReportMode, "TRANSFER_CARD")
				.isNull(MesStationPassRecordEntity::getRouteReturnId)
				.and(w -> w.isNull(MesStationPassRecordEntity::getExecutionKind)
						.or().eq(MesStationPassRecordEntity::getExecutionKind, "NORMAL"));
	}

	/** 从原报工和唯一派工定位冻结节点，再按本工序整张卡汇总，换班派工仍归同一节点。 */
	private void readCurrent(MesStationPassRecordEntity pass, MesTravelerPassBalanceDTO result) {
		var report = reports.selectOne(new LambdaQueryWrapper<MesTaskReportEntity>()
				.select(MesTaskReportEntity::getId, MesTaskReportEntity::getReportUnit)
				.eq(MesTaskReportEntity::getId, pass.getReportId())
				.eq(MesTaskReportEntity::getTenantId, pass.getTenantId())
				.eq(MesTaskReportEntity::getFactoryCode, pass.getFactoryCode())
				.eq(MesTaskReportEntity::getTaskCode, pass.getTaskCode())
				.eq(MesTaskReportEntity::getProduceTaskCode, pass.getProduceTaskCode())
				.eq(MesTaskReportEntity::getArrangeCode, pass.getArrangeCode())
				.eq(MesTaskReportEntity::getTransferCode, pass.getTransferCode())
				.isNull(MesTaskReportEntity::getRouteReturnId));
		if (report == null) {
			throw new CheckedException("原报工与过站凭证不一致，请核对原单");
		}
		result.setReportUnit(report.getReportUnit());
		var matches = arrangements.selectList(new LambdaQueryWrapper<MesTaskArrangeEntity>()
				.eq(MesTaskArrangeEntity::getTenantId, pass.getTenantId())
				.eq(MesTaskArrangeEntity::getFactoryCode, pass.getFactoryCode())
				.eq(MesTaskArrangeEntity::getTaskCode, pass.getTaskCode())
				.eq(MesTaskArrangeEntity::getProduceTaskCode, pass.getProduceTaskCode())
				.eq(MesTaskArrangeEntity::getCode, pass.getArrangeCode()).last("LIMIT 2"));
		if (matches.size() != 1) {
			throw new CheckedException("无法唯一核对原派工，请核对工序来源");
		}
		var arrange = matches.get(0);
		var parents = nodes.read(arrange).predecessors();
		if (parents.isEmpty()) {
			result.setBalanceNote("首工序无前序交接量");
			return;
		}
		var balance = quantities.balance(arrange, parents, pass.getTransferCode());
		BigDecimal difference = balance.difference();
		result.setSuppliedQuantity(decimal(balance.supply()))
				.setEffectiveGoodQuantity(decimal(balance.good()))
				.setDefectQuantity(decimal(balance.defects()))
				.setBalanceQuantity(decimal(difference));
		if (difference.signum() < 0) {
			result.setBalanceNote("本序合格及不良合计超过当前前序限额，请核对原报工和质量放行");
		}
	}

	/** 从成功过站原件读取当时的班次与卡余额，历史缺项保留为空。 */
	private void readSnapshot(String snapshot, MesTravelerPassBalanceDTO result) {
		if (snapshot == null || snapshot.isBlank()) {
			return;
		}
		try {
			var root = json.readTree(snapshot);
			if (root == null) {
				return;
			}
			result.setReportedShiftCode(root.path("reportedShiftCode").textValue())
					.setReportedShiftName(root.path("reportedShiftName").textValue());
			var value = root.get("travelerAvailableBefore");
			if (value == null || value.isNull()) {
				return;
			}
			if (!value.isTextual() || !value.textValue().matches("[0-9]+(\\.[0-9]+)?")) {
				throw new CheckedException("原过站前余额格式异常，请核对过站快照");
			}
			result.setAvailableBefore(decimal(new BigDecimal(value.asText())));
		} catch (JsonProcessingException error) {
			throw new CheckedException("原过站快照无法读取，请核对过站凭证");
		}
	}

	private static String decimal(BigDecimal value) {
		return value.stripTrailingZeros().toPlainString();
	}
}
