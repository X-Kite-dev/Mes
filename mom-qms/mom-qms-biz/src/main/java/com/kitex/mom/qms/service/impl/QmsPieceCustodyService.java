package com.kitex.mom.qms.service.impl;

import com.kitex.common.core.util.R;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.api.feign.RemoteMesInspectionPieceEntryService;
import com.kitex.mom.mes.dto.MesPieceCustody;
import com.kitex.mom.qms.dto.QmsReworkPieceApplicationDTO.Receipt;
import com.kitex.mom.qms.mapper.QmsReworkPieceRequestMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.function.Supplier;

import static com.kitex.mom.qms.service.impl.QmsInspectionEvidenceChecks.require;

/** 从质量原单办理车间交接。QMS 只读原申请，保管和退回由 MES 各自事务登记。 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class QmsPieceCustodyService {

	private final QmsInspectionHistorySupport access;
	private final QmsReworkPieceRequestService applications;
	private final QmsReworkPieceRequestMapper requests;
	private final QmsReworkPieceBasisService bases;
	private final RemoteMesInspectionPieceEntryService mes;

	/** PDA 已按实际检验任务找到原报工，再按规范码定位同厂原申请。 */
	public Receipt candidate(long task, long report, String canonical) {
		access.requireRead();
		require(requests.installed() && requests.ready(), "请先安装质检返工申请第 452 节");
		require(task > 0 && report > 0 && canonical != null && !canonical.isBlank(), "请选择本任务的实物报工");
		return requests.byReport(TenantContextHolder.getTenantId(), FactoryContextHolder.getFactoryCode(),
				task, report, canonical);
	}

	/** 按申请读取 MES 的原接件和退回时间，未接件返回空。 */
	public MesPieceCustody.Receipt read(long task, long piece, String request) {
		var row = application(task, piece, request);
		return verified(row, mes.custody(key(row)), true);
	}

	/** 首次接件核原申请、现场扫码、质量及生产原件；已接件的原号可直接恢复。 */
	public MesPieceCustody.Receipt receive(long task, long piece, String request, String scan) {
		access.requireWrite();
		var row = application(task, piece, request);
		checkScan(row, scan);
		var key = key(row);
		var old = verified(row, mes.custody(key), true);
		if (old != null) {
			return old;
		}
		require("REQUESTED".equals(row.status()), "原申请已撤回，不能接件");
		var delivery = bases.delivery(key, row);
		return send(row, () -> mes.receive(delivery), false);
	}

	/** 退件必须再次扫描同件。不依赖当前计划版本，避免后续改配导致实物无法归还。 */
	public MesPieceCustody.Receipt giveBack(long task, long piece, String request, String scan) {
		access.requireWrite();
		var row = application(task, piece, request);
		checkScan(row, scan);
		return send(row, () -> mes.giveBack(key(row)), true);
	}

	/** MES 已提交但应答丢失时直接取原单。退回只认已登记退回时间的凭证。 */
	private MesPieceCustody.Receipt send(Receipt row, Supplier<R<MesPieceCustody.Receipt>> command, boolean returning) {
		try {
			var result = verified(row, command.get(), false);
			require(!returning || result.returnedAt() != null, "尚未取得原件退回回执");
			return result;
		}
		catch (RuntimeException failure) {
			try {
				var saved = verified(row, mes.custody(key(row)), true);
				if (saved != null && (!returning || saved.returnedAt() != null)) {
					return saved;
				}
			}
			catch (RuntimeException unavailable) {
				if (unavailable != failure) {
					failure.addSuppressed(unavailable);
				}
			}
			throw failure;
		}
	}

	private Receipt application(long task, long piece, String request) {
		var row = applications.read(task, piece, request);
		require(row != null, "本厂所选样本未找到该返工申请");
		return row;
	}

	private static void checkScan(Receipt row, String scan) {
		require(scan != null && row.canonical().equals(scan.strip()), "请复扫本申请的规范单件码，所扫实物与申请不符");
	}

	private static MesPieceCustody.Key key(Receipt row) {
		return new MesPieceCustody.Key(Long.valueOf(row.tenantId()), row.factoryCode(), Long.valueOf(row.id()),
				row.requestId(), row.canonical());
	}

	private static MesPieceCustody.Receipt verified(Receipt row, R<MesPieceCustody.Receipt> reply, boolean nullable) {
		require(reply != null && reply.isOk(), reply == null ? "未收到 MES 交接回执" : reply.getMsg());
		var data = reply.getData();
		if (data == null && nullable) {
			return null;
		}
		require(data != null && row.tenantId().equals(data.tenantId()) && row.factoryCode().equals(data.factoryCode())
				&& row.id().equals(data.applicationId()) && row.requestId().equals(data.requestId())
				&& row.canonical().equals(data.canonical()) && row.reportId().equals(data.reportId())
				&& row.stockId().equals(data.stockId()) && row.issueNo().equals(data.issueNo())
				&& data.receiverId() != null && data.receivedAt() != null, "车间回执与质检申请的实物、报工或计划不符");
		return data;
	}
}
