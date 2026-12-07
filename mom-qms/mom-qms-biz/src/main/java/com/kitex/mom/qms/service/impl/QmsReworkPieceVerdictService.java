package com.kitex.mom.qms.service.impl;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.qms.dto.QmsReworkPieceApplicationDTO;
import com.kitex.mom.qms.dto.QmsReworkPieceVerdict.Command;
import com.kitex.mom.qms.dto.QmsReworkPieceVerdict.Receipt;
import com.kitex.mom.qms.mapper.QmsInspectionPieceMapper;
import com.kitex.mom.qms.mapper.QmsReworkPieceVerdictMapper;
import com.kitex.mom.qms.mapper.QmsPieceReworkApprovalMapper;
import com.kitex.mom.qms.dto.QmsPieceReworkApproval.Entry;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.SQLException;
import java.util.Objects;

import static com.kitex.mom.qms.service.impl.QmsInspectionEvidenceChecks.require;

/** 质检从原检验样本签发单件返工指令。签发与 MES 实际库存过账分别留证。 */
@Service
@RequiredArgsConstructor
public class QmsReworkPieceVerdictService {

	private final QmsInspectionHistorySupport access;
	private final QmsInspectionPieceMapper pieces;
	private final QmsReworkPieceRequestService applications;
	private final QmsReworkPieceBasisService basis;
	private final QmsReworkPieceVerdictMapper verdicts;
	private final QmsPieceReworkApprovalMapper approvals;

	/** 显示原申请的审批去向。已签发件沿首次权限原件，不随当前设置重算。 */
	@Transactional(readOnly = true)
	public Entry approval(long task, long piece, String request) {
		var row = original(task, piece, request);
		if (!approvals.installed()) {
			return new Entry("LEGACY", null);
		}
		return approvals.entry(Long.parseLong(row.tenantId()), row.factoryCode(), task, piece, row.requestId());
	}

	/** 查看所选申请的质量签发人及撤签状态。即使实物已退回仍可核原单。 */
	@Transactional(readOnly = true)
	public Receipt read(long task, long piece, String request) {
		var row = original(task, piece, request);
		requireInstalled();
		return verdicts.receipt(row);
	}

	/** 复核当前失败样本、原报工、来源计划及库存后签发。原申请号重送只回读首次指令。 */
	@Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
	public Receipt sign(long task, long piece, String request, Command command) {
		var row = locked(task, piece, request, command);
		require(command.reason() == null, "签发使用原申请的返工原因");
		var old = verdicts.receipt(row);
		if (old != null) {
			return old;
		}
		require("REQUESTED".equals(row.status()), "原返工申请已经撤回");
		var stock = basis.verifyForRequest(task, piece, row.fingerprint()).stock();
		require(row.stockId().equals(stock.id()) && Objects.equals(row.warehouseCode(), stock.warehouseCode())
				&& Objects.equals(row.siteCode(), stock.siteCode()), "本件库存或位置已变化，请核对原交接单");
		try {
			require(verdicts.sign(row, SecurityUtils.getUser().getId()) == 1, "原返工申请状态已变化");
		}
		catch (DataIntegrityViolationException failure) {
			if (failure.getMostSpecificCause() instanceof SQLException sql && "23503".equals(sql.getSQLState())
					&& sql.getMessage() != null && sql.getMessage().contains("fk_signed_piece_custody_454")) {
				throw new CheckedException("车间尚未接件或已退回，请核对原交接单");
			}
			throw failure;
		}
		return signed(row);
	}

	/** 质量处置岗撤签并留原因。重复撤签沿原人和原原因核对，不能用旧申请重签。 */
	@Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
	public Receipt revoke(long task, long piece, String request, Command command) {
		var row = locked(task, piece, request, command);
		var reason = command.reason() == null ? "" : command.reason().strip();
		require(!reason.isEmpty() && reason.length() <= 200, "请输入 1 至 200 字的撤签原因");
		var old = signed(row);
		long actor = SecurityUtils.getUser().getId();
		if (old.revokedAt() != null) {
			require(reason.equals(old.revokeReason()) && Long.toString(actor).equals(old.revokedBy()),
					"已存在其他撤签原件，请查询原指令");
			return old;
		}
		try {
			require(verdicts.revoke(row, actor, reason) == 1, "指令已变化，请核对原件");
		}
		catch (DataIntegrityViolationException failure) {
			if (failure.getMostSpecificCause() instanceof SQLException sql && "23503".equals(sql.getSQLState())
					&& sql.getMessage() != null && sql.getMessage().contains("fk_piece_posting_verdict_455")) {
				throw new CheckedException("车间已对本件判退过账，请核对原过账凭证");
			}
			throw failure;
		}
		return signed(row);
	}

	private Receipt signed(QmsReworkPieceApplicationDTO.Receipt row) {
		var receipt = verdicts.receipt(row);
		require(receipt != null, "原申请尚无返工签发凭证");
		return receipt;
	}

	private QmsReworkPieceApplicationDTO.Receipt locked(long task, long piece, String request, Command command) {
		String factory = access.requireWrite();
		requireInstalled();
		require(pieces.lockParent(task, TenantContextHolder.getTenantId(), factory) != null, "当前工厂未找到原检验任务");
		var row = original(task, piece, request);
		require(command != null && command.canonical() != null && row.canonical().equals(command.canonical().strip()),
				"请复扫本申请的规范单件码");
		return row;
	}

	private QmsReworkPieceApplicationDTO.Receipt original(long task, long piece, String request) {
		var row = applications.read(task, piece, request);
		require(row != null, "当前样本未找到该返工申请");
		return row;
	}

	private void requireInstalled() {
		require(verdicts.installed() && verdicts.ready(), "单件返工签发尚未启用，请核对数据库第 454 节");
	}
}
