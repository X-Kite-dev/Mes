package com.kitex.mom.qms.service.impl;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.qms.dto.QmsBatchReworkBasisDTO.Candidate;
import com.kitex.mom.qms.dto.QmsBatchReworkBasisDTO.Receipt;
import com.kitex.mom.qms.dto.QmsBatchReworkBasisDTO.ReceiptPage;
import com.kitex.mom.qms.dto.QmsBatchReworkBasisDTO.Review;
import com.kitex.mom.qms.dto.QmsBatchReworkBasisDTO.ReviewAction;
import com.kitex.mom.qms.dto.QmsBatchReworkBasisDTO.Share;
import com.kitex.mom.qms.dto.QmsBatchReworkBasisDTO.Status;
import com.kitex.mom.qms.dto.QmsBatchReworkBasisDTO.Submit;
import com.kitex.mom.qms.mapper.QmsBatchReworkBasisMapper;
import lombok.RequiredArgsConstructor;
import org.postgresql.util.PSQLException;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import static com.kitex.mom.qms.service.impl.QmsInspectionHistorySupport.require;

/** 批量返工实物依据按原任务核对、提名和独立复核，全部量及原件由原业务账检查。 */
@Service
@RequiredArgsConstructor
public class QmsBatchReworkBasisService {

	private static final String CANDIDATES = "mom_qms.batch_rework_candidates_with_plan_566(bigint,text,bigint)";
	private static final String RECEIPT = "mom_qms.batch_rework_basis_566(bigint,text,bigint,uuid)";
	private static final String LIST = "mom_qms.list_batch_rework_basis_566(bigint,text,bigint,integer,integer)";
	private static final String SUBMIT = "mom_qms.submit_batch_rework_basis_566(bigint,text,bigint,uuid,bigint,jsonb,text)";
	private static final String REVIEW = "mom_qms.review_batch_rework_basis_566(bigint,text,bigint,uuid,bigint,text,text)";
	private static final String INVALID = "批量返工实物原件或复核凭证待核";
	private static final int MAX_RECORDS = 50;
	private static final int MAX_PAGE = 10000;
	private static final int MAX_NOTE = 500;
	private static final BigDecimal MAX_QUANTITY = BigDecimal.valueOf(5000);
	private static final String MAX_ID = Long.toString(Long.MAX_VALUE);
	private static final Pattern ID = Pattern.compile("[1-9][0-9]{0,18}");
	private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");
	private static final Pattern DECIMAL = Pattern.compile("[0-9]+(?:\\.[0-9]+)?");
	private static final Set<String> MODES = Set.of("QUANTITY", "TRANSFER_CARD", "PACKAGE_QUANTITY");
	private static final Set<String> STOCK_STATES = Set.of("PENDING", "REJECTED");

	private final QmsInspectionHistorySupport access;
	private final QmsBatchReworkBasisMapper mapper;

	/** 在同一实际工厂读快照中读取当前原报工份额及已验证的实际计划归属。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public List<Candidate> candidates(long taskId) {
		var scope = scope(taskId, false);
		String raw = execute(CANDIDATES, null, () -> mapper.candidates(scope.tenant(), scope.factory(), taskId));
		require(raw != null, "未能核对该工序检验的批量返工候选原件");
		Candidate[] rows = QmsInspectionBasisJson.read(raw, Candidate[].class);
		require(rows != null, INVALID);
		var found = new HashSet<ShareKey>();
		for (Candidate row : rows) {
			verifyCandidate(row, found);
		}
		return List.of(rows);
	}

	/** 查询该任务的原号页，按数据库内同一快照核对总数与当前页。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public ReceiptPage list(long taskId, int page, int size) {
		var scope = scope(taskId, false);
		require(page > 0 && page <= MAX_PAGE && size > 0 && size <= MAX_RECORDS,
				"页码须为1至10000，每页可读1至50份实物依据");
		String raw = execute(LIST, null, () -> mapper.list(scope.tenant(), scope.factory(), taskId, page, size));
		require(raw != null, "未能核对该工序检验的批量返工实物依据");
		var result = QmsInspectionBasisJson.read(raw, ReceiptPage.class);
		require(result != null && result.records() != null && result.page() != null && result.page() == page
				&& result.size() != null && result.size() == size && result.total() != null && result.total() >= 0, INVALID);
		long remaining = result.total() - ((long) page - 1) * size;
		require(result.records().size() == Math.max(0, Math.min(size, remaining)), INVALID);
		var requestIds = new HashSet<String>();
		for (var item : result.records()) {
			verifyReceipt(item, taskId, null);
			require(requestIds.add(item.requestId()), INVALID);
		}
		return result;
	}

	/** 原号未形成时返回空，权限、数据库故障和原件损坏均需要明确报错。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Receipt receipt(long taskId, String requestId) {
		var scope = scope(taskId, false);
		String request = request(requestId);
		String raw = execute(RECEIPT, null, () -> mapper.receipt(scope.tenant(), scope.factory(), taskId, request));
		return raw == null ? null : decodeReceipt(raw, taskId, request);
	}

	/** 按原号登记所选份额。账内校验当前来源、数量与并发占用，出错整次回滚。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public Receipt submit(long taskId, Submit command) {
		var scope = scope(taskId, true);
		require(command != null, "请选择实际原件份额和原批次凭证");
		String request = request(command.requestId());
		String voucher = note(command.voucherNote(), "请填写1至500字的原批次凭证说明");
		List<Share> shares = selected(command.shares());
		String selected = QmsInspectionBasisJson.write(shares);
		String raw = execute(SUBMIT, request,
				() -> mapper.submit(scope.tenant(), scope.factory(), taskId, request, scope.actor(), selected, voucher));
		Receipt result = decodeReceipt(raw, taskId, request);
		var returned = new HashSet<Share>();
		for (var share : result.shares()) {
			returned.add(new Share(share.reportId(), share.stockId(), share.issueId(),
					decimal(share.quantity()).toPlainString(), share.evidenceToken()));
		}
		require(result.submittedBy().equals(Long.toString(scope.actor())) && result.voucherNote().equals(voucher)
				&& returned.equals(Set.copyOf(shares)), INVALID);
		return result;
	}

	/** 按同一原号批准、驳回或取消。数据库永久留存独立复核人员和原意见。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public Receipt review(long taskId, String requestId, Review command) {
		var scope = scope(taskId, true);
		String request = request(requestId);
		require(command != null && command.action() != null, "请选择批准、驳回或取消");
		ReviewAction action;
		try {
			action = ReviewAction.valueOf(command.action());
		} catch (IllegalArgumentException failure) {
			throw new CheckedException("请选择批准、驳回或取消", failure);
		}
		String reason = note(command.reason(), "请填写1至500字的复核或取消说明");
		String raw = execute(REVIEW, request,
				() -> mapper.review(scope.tenant(), scope.factory(), taskId, request, scope.actor(), action.name(), reason));
		Receipt result = decodeReceipt(raw, taskId, request);
		String actor = Long.toString(scope.actor());
		// 已取消的原号仍可恢复此前相同的批准，原批准和取消分别保留实名及意见。
		boolean matched = switch (action) {
			case APPROVE -> (result.status() == Status.APPROVED || result.status() == Status.CANCELLED)
					&& actor.equals(result.reviewedBy()) && reason.equals(result.reviewReason());
			case REJECT -> result.status() == Status.REJECTED
					&& actor.equals(result.reviewedBy()) && reason.equals(result.reviewReason());
			case CANCEL -> result.status() == Status.CANCELLED
					&& actor.equals(result.cancelledBy()) && reason.equals(result.cancelReason());
		};
		require(matched, INVALID);
		return result;
	}

	private Scope scope(long taskId, boolean write) {
		require(taskId > 0, "请选择当前工厂的原工序检验任务");
		String factory = write ? access.requireWrite() : access.requireRead();
		return new Scope(TenantContextHolder.getTenantId(), factory, SecurityUtils.getUser().getId());
	}

	/** 只把服务未安装、权限失败及读取失败作为错误返回，写结果不确定时保留原号核对入口。 */
	private String execute(String signature, String request, Supplier<String> call) {
		try {
			Boolean ready = mapper.available(signature);
			require(ready != null, "批量返工实物依据尚未启用，请核对数据库升级第566节");
			require(ready, "当前服务缺少批量返工实物依据的数据库执行权限");
			return call.get();
		} catch (DataAccessException failure) {
			if (request == null) {
				throw new CheckedException("暂时无法核对批量返工实物依据，请重试", failure);
			}
			if (failure.getMostSpecificCause() instanceof PSQLException error && "P0001".equals(error.getSQLState())) {
				// 第566节的业务拒绝使用明确的操作说明，省略数据库上下文、明细或参数。
				var response = error.getServerErrorMessage();
				String reason = response == null ? null : response.getMessage();
				if (!text(reason)) {
					reason = "原件或办理条件已变化，请按原号核对当前回执及凭证";
				}
				throw new CheckedException(reason + "。原号 " + request, failure);
			}
			throw new CheckedException("暂未确认办理结果，请按原号回查后重试。原号 " + request, failure);
		}
	}

	private void verifyCandidate(Candidate row, Set<ShareKey> found) {
		require(row != null && id(row.reportId()) && id(row.stockId()) && id(row.resultEventId())
				&& found.add(new ShareKey(row.reportId(), row.stockId(), null)) && token(row.evidenceToken())
				&& row.mode() != null && MODES.contains(row.mode()) && text(row.unit())
				&& row.stockState() != null && STOCK_STATES.contains(row.stockState())
				&& text(row.workOrderCode()) && text(row.operationCode()) && optionalText(row.stockCode())
				&& optionalText(row.siteCode()) && optionalText(row.warehouseCode()) && row.planSources() != null, INVALID);
		decimal(row.availableQty());
		decimal(row.failedQty());
		var issues = new HashSet<String>();
		for (var plan : row.planSources()) {
			require(plan != null && issues.add(plan.issueId()) && issue(plan.issueId(), plan.issueNo()), INVALID);
			require(plan.issueId() != null || row.planSources().size() == 1, INVALID);
			decimal(plan.quantity());
		}
	}

	private List<Share> selected(List<Share> shares) {
		require(shares != null && !shares.isEmpty() && shares.size() <= MAX_RECORDS, "请选择1至50笔原件份额");
		var found = new HashSet<ShareKey>();
		var normalized = new ArrayList<Share>(shares.size());
		BigDecimal total = BigDecimal.ZERO;
		for (Share share : shares) {
			require(share != null && id(share.reportId()) && id(share.stockId())
					&& (share.issueId() == null || id(share.issueId())) && token(share.evidenceToken())
					&& found.add(new ShareKey(share.reportId(), share.stockId(), share.issueId())),
					"所选原件缺少当前依据、来源无效或重复，请重新核对原凭证");
			var quantity = decimal(share.quantity());
			require(quantity.scale() <= 0 && quantity.compareTo(MAX_QUANTITY) <= 0, "每笔须使用1至5000的正整数质检数量");
			total = total.add(quantity);
			normalized.add(new Share(share.reportId(), share.stockId(), share.issueId(),
					quantity.toPlainString(), share.evidenceToken()));
		}
		require(total.compareTo(MAX_QUANTITY) <= 0, "本次批量返工实物份额合计不得超过5000");
		return normalized;
	}

	private Receipt decodeReceipt(String raw, long taskId, String request) {
		require(raw != null, INVALID);
		Receipt result = QmsInspectionBasisJson.read(raw, Receipt.class);
		verifyReceipt(result, taskId, request);
		return result;
	}

	/** 核对原任务、原号、份额去重，以及首次提交、独立复核和取消的已留存签名。 */
	private void verifyReceipt(Receipt row, long taskId, String request) {
		require(row != null && Long.toString(taskId).equals(row.taskId()) && row.requestId() != null
				&& request(row.requestId()).equals(row.requestId()) && (request == null || request.equals(row.requestId()))
				&& row.status() != null && id(row.submittedBy()) && savedNote(row.voucherNote())
				&& row.shares() != null && !row.shares().isEmpty() && row.shares().size() <= MAX_RECORDS, INVALID);
		var submitted = time(row.submittedAt());
		OffsetDateTime reviewed = null;
		if (row.status() == Status.SUBMITTED) {
			require(row.reviewedBy() == null && row.reviewedAt() == null && row.reviewReason() == null, INVALID);
		} else {
			require(id(row.reviewedBy()) && !row.submittedBy().equals(row.reviewedBy()) && savedNote(row.reviewReason()),
					INVALID);
			reviewed = time(row.reviewedAt());
			require(!reviewed.isBefore(submitted), INVALID);
		}
		if (row.status() == Status.CANCELLED) {
			require(id(row.cancelledBy()) && !row.submittedBy().equals(row.cancelledBy()) && savedNote(row.cancelReason())
					&& !time(row.cancelledAt()).isBefore(reviewed), INVALID);
		} else {
			require(row.cancelledBy() == null && row.cancelledAt() == null && row.cancelReason() == null, INVALID);
		}
		var found = new HashSet<ShareKey>();
		BigDecimal total = BigDecimal.ZERO;
		for (var share : row.shares()) {
			require(share != null && id(share.reportId()) && id(share.stockId()) && issue(share.issueId(), share.issueNo())
					&& token(share.evidenceToken()) && text(share.unit()) && text(share.workOrderCode())
					&& text(share.operationCode()) && optionalText(share.stockCode())
					&& found.add(new ShareKey(share.reportId(), share.stockId(), share.issueId())), INVALID);
			var quantity = decimal(share.quantity());
			require(quantity.scale() <= 0 && quantity.compareTo(MAX_QUANTITY) <= 0, INVALID);
			total = total.add(quantity);
		}
		require(total.compareTo(MAX_QUANTITY) <= 0, INVALID);
	}

	private String request(String value) {
		require(value != null && value.length() == 36, "请使用首次办理的有效请求号");
		try {
			String canonical = UUID.fromString(value).toString();
			require(canonical.equalsIgnoreCase(value), "请使用首次办理的有效请求号");
			return canonical;
		} catch (IllegalArgumentException failure) {
			throw new CheckedException("请使用首次办理的有效请求号", failure);
		}
	}

	private String note(String value, String message) {
		String normalized = value == null ? null : value.strip();
		require(savedNote(normalized), message);
		return normalized;
	}

	private boolean savedNote(String value) {
		return value != null && !value.isBlank() && value.equals(value.strip())
				&& value.codePointCount(0, value.length()) <= MAX_NOTE && value.indexOf('\0') < 0;
	}

	private boolean id(String value) {
		return value != null && ID.matcher(value).matches()
				&& (value.length() < MAX_ID.length() || value.compareTo(MAX_ID) <= 0);
	}

	private boolean issue(String issueId, String issueNo) {
		return issueId == null ? issueNo == null : id(issueId) && text(issueNo);
	}

	private boolean token(String value) {
		return value != null && HASH.matcher(value).matches();
	}

	private boolean text(String value) {
		return value != null && !value.isBlank() && value.length() <= 300 && value.chars().noneMatch(Character::isISOControl);
	}

	private boolean optionalText(String value) {
		return value == null || text(value);
	}

	private BigDecimal decimal(String value) {
		require(value != null && value.length() <= 64 && DECIMAL.matcher(value).matches(), "请核对原件的正数数量文本");
		var result = new BigDecimal(value).stripTrailingZeros();
		require(result.signum() > 0, "请核对原件的正数数量文本");
		return result;
	}

	private OffsetDateTime time(String value) {
		require(value != null && value.length() <= 40, INVALID);
		try {
			return OffsetDateTime.parse(value);
		} catch (DateTimeParseException failure) {
			throw new CheckedException(INVALID, failure);
		}
	}

	private record Scope(long tenant, String factory, long actor) {
	}

	private record ShareKey(String reportId, String stockId, String issueId) {
	}
}
