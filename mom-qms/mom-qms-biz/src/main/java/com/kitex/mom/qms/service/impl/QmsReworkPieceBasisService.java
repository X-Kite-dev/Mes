package com.kitex.mom.qms.service.impl;

import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.api.feign.RemoteMesInspectionPieceEntryService;
import com.kitex.mom.mes.dto.MesPieceCustody;
import com.kitex.mom.mes.dto.MesReworkPieceSource;
import com.kitex.mom.qms.dto.QmsReworkPieceApplicationDTO.Receipt;
import com.kitex.mom.qms.dto.QmsProcedureDispositionBasisDTO;
import com.kitex.mom.qms.mapper.QmsInspectionPieceMapper;
import com.kitex.mom.qms.mapper.QmsReworkPieceBasisMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;

import static com.kitex.mom.qms.service.impl.QmsInspectionEvidenceChecks.require;

/** 质检员在原不合格样本上确认返工实物依据。保存证据不消耗待处置量，也不派发返工工单。 */
@Service
@RequiredArgsConstructor
public class QmsReworkPieceBasisService {

	private final QmsInspectionHistorySupport access;
	private final QmsInspectionPieceService pieces;
	private final QmsInspectionPieceMapper pieceRows;
	private final QmsProcedureDispositionService dispositions;
	private final RemoteMesInspectionPieceEntryService mes;
	private final QmsReworkPieceBasisMapper mapper;

	/**
	 * @param version 逐件返工依据的原文版本
	 * @param pieceId 本次检验实际登记的不合格样本主键文本
	 * @param failedRecordIds 该样本判为不合格的检验结果主键文本，按稳定顺序留存
	 * @param eventId 核实时最新的正式质量事件主键文本
	 * @param eventFingerprint 正式质量事件摘要
	 * @param source 原生产报工、过站与归属一件的来源计划
	 */
	public record Basis(int version, String pieceId, List<String> failedRecordIds, String eventId,
			String eventFingerprint, MesReworkPieceSource.Proof source) {
	}

	/**
	 * @param basis 当时核实的质量与生产事实
	 * @param fingerprint 该份依据的确定性摘要
	 * @param actorId 确认人员主键文本，仅预览时为空
	 * @param confirmedAt 数据库保存的确认时刻，预览时为空
	 */
	public record View(Basis basis, String fingerprint, String actorId, String confirmedAt) {
	}

	/** 预览当前样本、正式判定及 MES 单件来源。任一不符时拒绝生成待确认依据。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public View preview(long task, long piece) {
		access.requireRead();
		requireInstalled();
		return inspect(task, piece);
	}

	/** 按摘要回查指定原件，省略摘要时读取最近一次确认。历史回执只依赖本域。 */
	@Transactional(readOnly = true)
	public View receipt(long task, long piece, String fingerprint) {
		access.requireRead();
		requireInstalled();
		require(fingerprint == null || fingerprint.matches("[0-9a-f]{64}"), "实物依据摘要无效");
		return saved(task, piece, fingerprint);
	}

	/**
	 * 确认或恢复该指纹的原件。持原任务锁核最新质量事件，再按 MES 当前实物复核；
	 * 同号重试先返回原回执，原计划重新核定后可从新预览留存新的版本。
	 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public View confirm(long task, long piece, String fingerprint) {
		access.requireWrite();
		requireInstalled();
		require(fingerprint != null && fingerprint.matches("[0-9a-f]{64}"), "请先核对当前实物依据");
		Long tenant = TenantContextHolder.getTenantId();
		String factory = FactoryContextHolder.getFactoryCode();
		require(pieceRows.lockParent(task, tenant, factory) != null, "当前工厂未找到原质检任务");
		var old = saved(task, piece, fingerprint);
		if (old != null) {
			return old;
		}
		var current = inspect(task, piece);
		require(fingerprint.equals(current.fingerprint()), "原质检事件、单件或计划归属已变化，请重新核对");
		long actor = SecurityUtils.getUser().getId();
		require(mapper.insert(tenant, factory, task, piece, actor, fingerprint,
				QmsInspectionBasisJson.write(current.basis())) == 1, "返工实物依据保存失败");
		var receipt = saved(task, piece, fingerprint);
		require(receipt != null, "未读回本次返工实物依据");
		return receipt;
	}

	private void requireInstalled() {
		require(mapper.installed(), "返工实物依据尚未启用，请核对数据库升级第 451 节");
	}

	private View saved(long task, long piece, String fingerprint) {
		Long tenant = TenantContextHolder.getTenantId();
		String factory = FactoryContextHolder.getFactoryCode();
		var row = mapper.saved(tenant, factory, task, piece, fingerprint);
		if (row == null) {
			return null;
		}
		require(QmsInspectionBasisJson.sha(row.payload()).equals(row.fingerprint()), "原实物依据摘要不一致");
		var basis = QmsInspectionBasisJson.read(row.payload(), Basis.class);
		require(basis.version() == 1 && Long.toString(piece).equals(basis.pieceId()) && basis.source() != null
				&& Long.toString(task).equals(basis.source().inspectionId())
				&& tenant.toString().equals(basis.source().tenantId()) && factory.equals(basis.source().factoryCode()),
				"原实物依据与样本或组织不一致");
		return new View(basis, row.fingerprint(), row.actorId(), row.confirmedAt().toInstant().toString());
	}

	/** 申请时重核原依据，同时从同次 MES 快照核对实物库存。调用方已持有原质检任务锁。 */
	MesReworkPieceSource.Handover verifyForRequest(long task, long piece, String fingerprint) {
		var prior = saved(task, piece, fingerprint);
		require(prior != null, "请先留存该不合格样本的返工依据");
		var current = current(task, piece);
		var quality = current.quality();
		var reply = mes.reworkStock(new MesReworkPieceSource.StockQuery(current.query(),
				Long.valueOf(quality.eventId()), quality.fingerprint()));
		require(reply != null && reply.isOk() && reply.getData() != null && reply.getData().stock() != null,
				reply != null && !reply.isOk() ? reply.getMsg() : "未取得该件的 MES 待判库存");
		var handover = reply.getData();
		require(handover.stock().id() != null && handover.stock().id().matches("[1-9][0-9]{0,18}")
				&& handover.source() != null, "MES 未返回有效库存行及原件凭证");
		require(samePieceBasis(task, prior.basis(), view(piece, current, handover.source()).basis()), "依据已变化，请重新核对并留存");
		return handover;
	}

	/** 从所选原申请构造交接依据，实时库存与生产计划由 MES 在写入保管凭证的事务内重核。 */
	MesPieceCustody.Delivery delivery(MesPieceCustody.Key key, Receipt row) {
		long task = Long.parseLong(row.taskId());
		long piece = Long.parseLong(row.pieceId());
		var prior = saved(task, piece, row.fingerprint());
		require(prior != null, "质检申请缺少原样本依据");
		var now = current(task, piece);
		var proof = prior.basis().source();
		require(samePieceBasis(task, prior.basis(), view(piece, now, proof).basis()), "检验项或质量判定已变，请回查原申请");
		return new MesPieceCustody.Delivery(key, new MesReworkPieceSource.StockQuery(now.query(),
				Long.valueOf(now.quality().eventId()), now.quality().fingerprint()), proof,
				new MesReworkPieceSource.Stock(row.stockId(), row.warehouseCode(), row.siteCode()));
	}

	/** 已留存的失败检验项、实物和计划均须相同；只能跨过本批其他件已确认的返工。 */
	private boolean samePieceBasis(long task, Basis original, Basis current) {
		if (original.equals(current)) {
			return true;
		}
		return original.version() == current.version() && original.pieceId().equals(current.pieceId())
				&& original.failedRecordIds().equals(current.failedRecordIds()) && original.source().equals(current.source())
				&& mapper.siblingChecksInstalled()
				&& mapper.onlySiblingReworks(TenantContextHolder.getTenantId(), FactoryContextHolder.getFactoryCode(), task,
						Long.parseLong(original.source().reportId()), Long.parseLong(original.eventId()), original.eventFingerprint(),
						Long.parseLong(current.eventId()), current.eventFingerprint());
	}

	/** 同一次核对的检验判定、失败检验项及传给 MES 的原报检身份。 */
	private record Current(QmsProcedureDispositionBasisDTO quality, List<String> failed, MesReworkPieceSource.Query query) {
	}

	private View inspect(long taskId, long pieceId) {
		var current = current(taskId, pieceId);
		var reply = mes.reworkSource(current.query());
		require(reply != null && reply.isOk() && reply.getData() != null,
				reply != null && !reply.isOk() ? reply.getMsg() : "未取得本件 MES 生产依据");
		return view(pieceId, current, reply.getData());
	}

	/** 仅取尚有待判余额且未按批放行的不合格批中有逐件失败记录的原样本。批级累计放行不能识别剩余实物。 */
	private Current current(long taskId, long pieceId) {
		require(taskId > 0 && pieceId > 0, "请选择原质检任务和样本");
		var checked = pieces.checked(taskId, pieceId);
		var task = checked.task();
		var quality = dispositions.pieceBasis(taskId);
		require("EVENT".equals(quality.mode()) && quality.eligible() && Objects.equals(quality.usable(), 0)
				&& "UN_QUALIFIED".equals(quality.result()) && quality.eventId() != null && quality.fingerprint() != null,
				"须选择有正式不合格判定且尚未处置的检验任务");
		var failed = checked.piece().samples().stream().filter(sample -> Boolean.FALSE.equals(sample.qualified()))
				.map(sample -> sample.recordId()).sorted().toList();
		require(!failed.isEmpty(), "该样本没有不合格检验项");
		var query = new MesReworkPieceSource.Query(taskId, task.getTenantId(), task.getFactoryCode(),
				task.getSourceRequestId(), task.getSourceRequestFingerprint(), task.getOrderNo(), task.getSourceTaskCode(),
				task.getLabelType(), task.getMatCode(), task.getProcessCode(), task.getStandardId(), task.getBatchNo(),
				task.getOrderId(), task.getNum(), task.getDelFlag(), checked.piece().identifier());
		return new Current(quality, failed, query);
	}

	private View view(long pieceId, Current current, MesReworkPieceSource.Proof source) {
		var query = current.query();
		require(source != null && query.tenantId().toString().equals(source.tenantId())
				&& query.factoryCode().equals(source.factoryCode()) && query.inspectionId().toString().equals(source.inspectionId())
				&& query.identifier().equals(source.identifier()) && Objects.equals(query.requestId(), source.requestId())
				&& Objects.equals(query.taskCode(), source.taskCode()) && Objects.equals(query.operationCode(), source.operationCode()),
				"MES 返回的来源与原检验样本不符");
		require(source.canonicalIdentifier() != null && !source.canonicalIdentifier().isBlank()
				&& source.reportId() != null && source.reportId().matches("[1-9][0-9]*")
				&& source.passId() != null && source.passId().matches("[1-9][0-9]*")
				&& source.issueNo() != null && !source.issueNo().isBlank() && source.unit() != null && !source.unit().isBlank(),
				"MES 单件来源缺少规范码、原报工、过站、计划或单位");
		var basis = new Basis(1, Long.toString(pieceId), current.failed(), current.quality().eventId(),
				current.quality().fingerprint(), source);
		return new View(basis, QmsInspectionBasisJson.sha(QmsInspectionBasisJson.write(basis)), null, null);
	}
}
