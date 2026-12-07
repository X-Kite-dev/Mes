package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.dto.MesTaskReportVO;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.enums.ReportModeEnum;
import com.kitex.mom.mes.mapper.MesApsSourceQuantityEventMapper;
import com.kitex.mom.mes.mapper.MesAssemblyReworkSwapMapper;
import com.kitex.mom.mes.mapper.MesComponentAssemblyMapper;
import com.kitex.mom.mes.mapper.MesPieceReworkEpochMapper;
import com.kitex.mom.mes.mapper.MesPieceReworkExecutionMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * 在正式逐件返工报工事务内移交原判退件，并核对同件复检来源。
 */
@Service
@RequiredArgsConstructor
public class MesPieceReworkExecution {

	private final MesPieceReworkExecutionMapper execution;
	private final MesApsSourceQuantityEventMapper approvedSources;
	private final MesPieceReworkEpochMapper epochs;
	private final MesComponentAssemblyMapper assembly;
	private final MesAssemblyReworkSwapMapper swaps;

	/**
	 * 查询已核对组织归属的返工任务。普通批级返工没有逐件原件，沿原报工合同执行。
	 * 数据库处于分段升级时，已有逐件原件的任务必须等库存移交协议部署后再报工。
	 *
	 * @param task 当前组织的正式 MES 工单
	 * @return 原件关联，普通返工或非返工返回空
	 */
	public MesPieceReworkExecutionMapper.Origin origin(MesTaskEntity task) {
		if (!"REWORK".equals(task.getResourceType()) || !"PROCEDURE".equals(task.getSourceInspectionType())
				|| task.getSourceInspectionTaskId() == null || task.getSourceHandleRecordId() == null) {
			return null;
		}
		if (execution.installed()) {
			return execution.origin(task.getTenantId(), task.getFactoryCode(), task.getId());
		}
		if (approvedSources.pieceCreationInstalled() && approvedSources.creationOrigin(task.getTenantId(),
				task.getFactoryCode(), task.getSourceInspectionTaskId(), task.getSourceHandleRecordId(),
				task.getSourceTaskCode()) != null) {
			throw new CheckedException("逐件返工库存移交尚未部署，请先完成 V4 第 457 节升级");
		}
		return null;
	}

	/** 换码解析后只接受原判退件。原件含装配组件时，在实际扣库前核对留用条件。 */
	void validateReport(MesPieceReworkExecutionMapper.Origin origin, MesTaskArrangeEntity arrange, MesTaskReportVO report,
			ReportModeEnum mode, boolean routeReturn) {
		if (origin == null) {
			return;
		}
		if (routeReturn || (mode != ReportModeEnum.ONE_CODE && mode != ReportModeEnum.PACKAGE_ONE_CODE)
				|| report.getPassNum() == null || BigDecimal.ONE.compareTo(report.getPassNum()) != 0) {
			throw new CheckedException("逐件返工请在原返工派工按单件扫码报工，每次报工一件");
		}
		if (!Objects.equals(origin.canonical(), report.getTransferCode())) {
			throw new CheckedException("扫码实物与这张返工单批准的原判退件不一致，请核对原件");
		}
		String issue = null;
		if (swaps.installed()) {
			issue = swaps.reportIssue(arrange.getTenantId(), arrange.getFactoryCode(), arrange.getId(), report.getTransferCode());
		}
		else if (assembly.reworkInstalled()) {
			issue = assembly.reworkRetentionIssue(arrange.getTenantId(), arrange.getFactoryCode(), arrange.getId(), report.getTransferCode());
		}
		if (issue != null) {
			throw new CheckedException(issue);
		}
	}

	/** 原报告写入后锁定换件安装，新件沿现有GOOD投料分配与实际移交端口完成。 */
	void bindReplacement(MesPieceReworkExecutionMapper.Origin origin, MesTaskArrangeEntity arrange,
			MesTaskReportEntity report) {
		if (origin != null && swaps.installed() && !Boolean.TRUE.equals(swaps.bind(arrange.getTenantId(),
				arrange.getFactoryCode(), arrange.getId(), report.getId(), report.getTransferCode()))) {
			throw new CheckedException("实际返工换件未能绑定本次报工，已回滚");
		}
	}

	/** 逐件返工后的质量结论由原复检任务办理，现场直接上报不良无法完成该单的复检交接。 */
	void requireReinspectionPath(MesTaskEntity task) {
		if (origin(task) != null) {
			throw new CheckedException("逐件返工请复扫原件登记返工产出，再由复检任务判定合格或不合格");
		}
	}

	/** 与该次报工、库存入账、过站和报工回执同事务；任何必要写失败均回滚。 */
	@Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
	public void post(MesPieceReworkExecutionMapper.Origin origin, MesTaskEntity task, MesTaskReportEntity report) {
		if (origin != null && execution.post(origin.applicationId(), task.getTenantId(), task.getFactoryCode(),
				task.getId(), report.getId(), IdWorker.getId()) != 1) {
			throw new CheckedException("原判退件移交未登记，返工报工已回滚");
		}
	}

	/**
	 * 逐件复检须有同件移交凭证。升级前已经入账的结果按原累计确认，无凭证时只响应原量重放。
	 *
	 * @return 是否继续执行本次库存质量同步
	 */
	boolean mayPostReinspection(MesTaskEntity task, String operation, boolean replay) {
		// 与回传发送端共用已锁定工单世代，撤回进展未决时禁止旧复检结果改变实物。
		if ("PROCEDURE".equals(task.getSourceInspectionType()) && epochs.recallInstalled()
				&& epochs.recallInProgress(task.getTenantId(), task.getFactoryCode(), task.getId(),
						Objects.requireNonNullElse(task.getCompletionVersion(), 0))) {
			throw new CheckedException("原返工完工正在受控撤回，复检结果须先核对原撤回回执");
		}
		var original = origin(task);
		if (original == null || execution.hasExecution(task.getTenantId(), task.getFactoryCode(), task.getId(),
				original.applicationId(), operation)) {
			return true;
		}
		if (replay) {
			return false;
		}
		throw new CheckedException("缺少逐件返工实物移交凭证，请核对原判退库存和返工派工");
	}

	/** 由实际返工工单锁保护本轮 QMS 结果读回及落账，旧事件重投只返回原回执。 */
	boolean epochResult(MesTaskEntity task, com.kitex.mom.mes.dto.MesPieceReworkEpochResultDTO result,
			boolean recorded) {
		Integer state = epochs.synchronizeResult(task.getTenantId(), task.getFactoryCode(), task.getId(), result, recorded);
		if (!Integer.valueOf(0).equals(state) && !Integer.valueOf(1).equals(state)) {
			throw new CheckedException("逐件返工复检回执状态无效，须按原号核对");
		}
		return state == 0;
	}
}
