package com.kitex.mom.qms.service.impl;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.qms.mapper.QmsInspectionPieceMapper;
import com.kitex.mom.qms.mapper.QmsReworkPieceRequestMapper;
import com.kitex.mom.qms.dto.QmsReworkPieceApplicationDTO.Receipt;
import com.kitex.mom.qms.dto.QmsReworkPieceApplicationDTO.Application;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.SQLException;

import static com.kitex.mom.qms.service.impl.QmsInspectionEvidenceChecks.require;

/** 质检员凭已确认依据发起单件返工申请，待车间交接期间保留原判定及待处置数量。 */
@Service
@RequiredArgsConstructor
public class QmsReworkPieceRequestService {

	private final QmsInspectionHistorySupport access;
	private final QmsInspectionPieceMapper pieces;
	private final QmsReworkPieceBasisService basis;
	private final QmsReworkPieceRequestMapper requests;

	/** 回查所选样本的申请，指定原请求号时也可恢复已经撤回的回执。 */
	@Transactional(readOnly = true)
	public Receipt read(long task, long piece, String request) {
		access.requireRead();
		requireReady();
		if (request != null) {
			requireRequest(request);
		}
		return find(task, piece, request);
	}

	/** 先锁原任务检查已有原号，再核 MES 当前库存和计划。重送旧号始终回读原申请。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public Receipt submit(long task, long piece, String request, Application form) {
		access.requireWrite();
		requireRequest(request);
		require(form != null && form.fingerprint() != null && form.fingerprint().matches("[0-9a-f]{64}"),
				"请先留存并核对原实物依据");
		String reason = form.reason() == null ? "" : form.reason().strip();
		require(!reason.isBlank() && reason.length() <= 200, "请输入 1 至 200 字的返工原因");
		lock(task);
		long actor = SecurityUtils.getUser().getId();
		var old = find(task, piece, request);
		if (old != null) {
			require(old.fingerprint().equals(form.fingerprint()) && old.reason().equals(reason)
					&& old.actorId().equals(Long.toString(actor)), "原请求的申请人、依据或原因不一致");
			return old;
		}
		var latest = find(task, piece, null);
		require(latest == null || !"REQUESTED".equals(latest.status()), "该件已有待交接申请，请查看原单");
		var handover = basis.verifyForRequest(task, piece, form.fingerprint());
		var source = handover.source();
		var stock = handover.stock();
		require(requests.insert(request, TenantContextHolder.getTenantId(), FactoryContextHolder.getFactoryCode(),
				task, piece, form.fingerprint(), source.canonicalIdentifier(), Long.parseLong(source.reportId()),
				source.issueNo(), Long.parseLong(stock.id()), stock.warehouseCode(), stock.siteCode(), reason, actor) == 1,
				"逐件返工申请未保存");
		return requiredReceipt(task, piece, request);
	}

	/** 处置岗撤回待交接原单，重复撤回只读取第一次撤回凭证。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public Receipt withdraw(long task, long piece, String request) {
		access.requireWrite();
		requireRequest(request);
		lock(task);
		var old = requiredReceipt(task, piece, request);
		if ("WITHDRAWN".equals(old.status())) {
			return old;
		}
		try {
			require(requests.withdraw(TenantContextHolder.getTenantId(), FactoryContextHolder.getFactoryCode(),
					task, piece, request, SecurityUtils.getUser().getId()) == 1, "申请状态已变，请核对原单");
		}
		catch (DataIntegrityViolationException failure) {
			// 车间接件和质检撤回同时办理时，由原单状态外键裁决，无需依赖远程预查询。
			if (failure.getMostSpecificCause() instanceof SQLException sql && "23503".equals(sql.getSQLState())
					&& sql.getMessage() != null && sql.getMessage().contains("fk_active_rework_application_453")) {
				throw new CheckedException("该件已由车间接收，请先退回实物，再撤回返工申请");
			}
			throw failure;
		}
		return requiredReceipt(task, piece, request);
	}

	private Receipt requiredReceipt(long task, long piece, String request) {
		var row = find(task, piece, request);
		require(row != null, "当前组织及原样本未查到该申请");
		return row;
	}

	private Receipt find(long task, long piece, String request) {
		return requests.find(TenantContextHolder.getTenantId(), FactoryContextHolder.getFactoryCode(), task, piece, request);
	}

	private void lock(long task) {
		requireReady();
		require(pieces.lockParent(task, TenantContextHolder.getTenantId(), FactoryContextHolder.getFactoryCode()) != null,
				"当前工厂未找到原质检任务");
	}

	private void requireReady() {
		require(requests.installed() && requests.ready(), "逐件返工申请未启用，请核对数据库升级第 452 节");
	}

	private static void requireRequest(String request) {
		require(request != null && request.matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}"),
				"返工申请请求号无效");
	}
}
