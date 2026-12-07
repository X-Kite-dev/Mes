package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.type.LogicalType;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.dto.MesBatchReworkCustodyDTO.Check;
import com.kitex.mom.mes.dto.MesBatchReworkCustodyDTO.Command;
import com.kitex.mom.mes.dto.MesBatchReworkCustodyDTO.Posting;
import com.kitex.mom.mes.dto.MesBatchReworkCustodyDTO.PostingCommand;
import com.kitex.mom.mes.dto.MesBatchReworkCustodyDTO.State;
import com.kitex.mom.mes.dto.MesBatchReworkCustodyDTO.Stock;
import com.kitex.mom.mes.dto.MesBatchReworkCustodyDTO.VerificationMode;
import com.kitex.mom.mes.dto.MesBatchReworkCustodyDTO.View;
import com.kitex.mom.mes.mapper.MesBatchReworkCustodyMapper;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** MES 保管获批的原实物份额，接件和退回均保存现场凭证及首次动作号。 */
@Service
@RequiredArgsConstructor
public class MesBatchReworkCustodyService {

	private static final String READ = "mom_mes.batch_rework_custody_567(bigint,text,bigint,uuid)";
	private static final String RECEIVE = "mom_mes.receive_batch_rework_custody_567(bigint,text,bigint,uuid,uuid,bigint,jsonb)";
	private static final String RETURN = "mom_mes.return_batch_rework_custody_567(bigint,text,bigint,uuid,uuid,bigint,jsonb)";
	private static final String POSTING = "mom_mes.batch_rework_stock_receipt_568(bigint,text,bigint,uuid)";
	private static final String POST = "mom_mes.post_batch_rework_stock_568(bigint,text,bigint,uuid,uuid,bigint,jsonb)";
	private static final String INVALID = "批量返工原实物交接凭证、范围或数量待核";
	private static final String NIL_UUID = new UUID(0L, 0L).toString();
	private static final int MAX_STOCKS = 50;
	private static final int MAX_EVIDENCE = 500;
	private static final int MAX_DOCUMENT = 400_000;
	private static final BigDecimal MAX_QUANTITY = BigDecimal.valueOf(5000);
	private static final String MAX_ID = Long.toString(Long.MAX_VALUE);
	private static final Pattern ID = Pattern.compile("[1-9][0-9]{0,18}");
	private static final Pattern QUANTITY = Pattern.compile("[0-9]+(?:\\.[0-9]+)?");
	private static final JsonMapper JSON = JsonMapper.builder()
			.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
			.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
			.withCoercionConfig(LogicalType.Textual, config -> config
					.setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
					.setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
					.setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail))
			.build();

	private final MesActualFactoryAccessService access;
	private final MesBatchReworkCustodyMapper mapper;

	/** 按同厂同任务原批准号读取当前可办状态或原交接凭证。无该原件时返回空。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public View read(long taskId, String basisId) {
		Scope scope = scope(taskId, basisId, "read");
		String raw = execute(READ, null, () -> mapper.read(scope.tenant(), scope.factory(), taskId, scope.basis()));
		return raw == null ? null : verified(raw, taskId, scope.basis());
	}

	/** 现场点齐已批准原件后整份接收。数据库核当前证据、实际库存和独立接件人。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public View receive(long taskId, String basisId, String raw) {
		return apply(taskId, basisId, raw, false);
	}

	/** 按原号退回在保管的整份原件，保留首次接件和退回履历。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public View giveBack(long taskId, String basisId, String raw) {
		return apply(taskId, basisId, raw, true);
	}

	/** 读取同一批准原号已正式提交的判退库存凭证，无过账时为空。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Posting posting(long task, String basisId) {
		return existingPosting(task, scope(task, basisId, "read"), null);
	}

	/** 以实际保管份额申请判退过账，本地生成库存及证明标识，数据库锁内裁决正式授权和存量。 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public Posting post(long task, String basisId, String raw) {
		Scope scope = scope(task, basisId, "write");
		String invalid = "请提交原批准范围内首次判退过账的有效动作号";
		require(raw != null && !raw.isBlank() && raw.length() <= 1000, invalid);
		var command = decode(raw, PostingCommand.class, invalid);
		require(command != null, invalid);
		String action = canonicalUuid(command.actionId(), invalid);
		require(!NIL_UUID.equals(action), invalid);
		Posting old = existingPosting(task, scope, action);
		if (old != null) {
			verifyPoster(old, scope, action);
			return old;
		}
		String custodyRaw = execute(READ, action, () -> mapper.read(scope.tenant(), scope.factory(), task, scope.basis()));
		require(custodyRaw != null, "尚未取得该批准原号的车间实物交接");
		View custody = verified(custodyRaw, task, scope.basis());
		require(custody.state() == State.HELD, "须先核对车间保管中的原件及正式签发");
		var identifiers = new ArrayList<PostingIdentifiers>();
		var stocks = new HashMap<String, Stock>();
		for (Stock stock : custody.stocks()) {
			stocks.put(stock.stockId(), stock);
			identifiers.add(new PostingIdentifiers(stock.stockId(), Long.toString(IdWorker.getId()),
					Long.toString(IdWorker.getId())));
		}
		String payload = encode(identifiers);
		String saved = execute(POST, action, () -> mapper.post(scope.tenant(), scope.factory(), task, scope.basis(),
				action, scope.actor(), payload));
		Posting result = verifiedPosting(saved, task, scope.basis());
		verifyPoster(result, scope, action);
		for (var line : result.lines()) {
			var stock = stocks.remove(line.stockId());
			require(stock != null && stock.reportId().equals(line.reportId()) && stock.unit().equals(line.unit())
					&& quantity(stock.quantity(), INVALID).compareTo(quantity(line.quantity(), INVALID)) == 0, INVALID);
		}
		require(stocks.isEmpty(), INVALID);
		return result;
	}

	private Posting existingPosting(long task, Scope scope, String action) {
		String raw = execute(POSTING, action, () -> mapper.posting(scope.tenant(), scope.factory(), task, scope.basis()));
		return raw == null ? null : verifiedPosting(raw, task, scope.basis());
	}

	private void verifyPoster(Posting receipt, Scope scope, String action) {
		require(action.equals(receipt.postingActionId()) && Long.toString(scope.actor()).equals(receipt.postedBy()),
				"该批准已有其他动作或人员的库存过账，请查询首次过账凭证");
	}

	private Posting verifiedPosting(String raw, long task, String basis) {
		require(raw != null, INVALID);
		var receipt = decode(raw, Posting.class, INVALID);
		require(receipt != null && Long.toString(task).equals(receipt.taskId()) && basis.equals(receipt.basisId())
				&& receipt.authorizationId() != null
				&& receipt.authorizationId().equals(canonicalUuid(receipt.authorizationId(), INVALID))
				&& receipt.lines() != null && !receipt.lines().isEmpty() && receipt.lines().size() <= MAX_STOCKS, INVALID);
		event(true, receipt.postedBy(), receipt.postedAt(), receipt.postingActionId());
		var stocks = new HashSet<String>();
		var proofs = new HashSet<String>();
		BigDecimal total = BigDecimal.ZERO;
		for (var line : receipt.lines()) {
			require(line != null && id(line.stockId()) && stocks.add(line.stockId()) && id(line.resultStockId())
					&& id(line.reportId()) && id(line.proofId()) && proofs.add(line.proofId()) && text(line.unit(), 100),
					INVALID);
			total = total.add(quantity(line.quantity(), INVALID));
		}
		require(total.compareTo(MAX_QUANTITY) <= 0, INVALID);
		return receipt;
	}

	private View apply(long taskId, String basisId, String raw, boolean returning) {
		Scope scope = scope(taskId, basisId, "write");
		Command input = normalized(raw);
		String checks = encode(input.checks());
		String saved;
		if (returning) {
			saved = execute(RETURN, input.actionId(), () -> mapper.giveBack(scope.tenant(), scope.factory(), taskId,
					scope.basis(), input.actionId(), scope.actor(), checks));
		} else {
			saved = execute(RECEIVE, input.actionId(), () -> mapper.receive(scope.tenant(), scope.factory(), taskId,
					scope.basis(), input.actionId(), scope.actor(), checks));
		}
		View result = verified(saved, taskId, scope.basis());
		// 校验本次实际动作。接件的原号在日后退回后仍应能回查原接件及后续退回。
		String actor = Long.toString(scope.actor());
		if (returning) {
			require(result.state() == State.RETURNED && actor.equals(result.returnedBy())
					&& input.actionId().equals(result.returnActionId()), INVALID);
		} else {
			require((result.state() == State.HELD || result.state() == State.RETURNED) && actor.equals(result.receivedBy())
					&& input.actionId().equals(result.receiveActionId()), INVALID);
		}
		var expected = new HashMap<String, Check>();
		for (Check check : input.checks()) {
			expected.put(check.stockId(), check);
		}
		for (Stock stock : result.stocks()) {
			String evidence = returning ? stock.returnedEvidence() : stock.receivedEvidence();
			require(new Check(stock.stockId(), quantity(stock.quantity(), INVALID).toPlainString(), evidence)
					.equals(expected.remove(stock.stockId())), INVALID);
		}
		require(expected.isEmpty(), INVALID);
		return result;
	}

	private Scope scope(long taskId, String basisId, String permission) {
		String factory = access.require(permission);
		require(taskId > 0, "请从当前工厂的原工序检验进入批返工交接");
		return new Scope(TenantContextHolder.getTenantId(), factory, canonicalUuid(basisId, "原质量批准编号无效"),
				SecurityUtils.getUser().getId());
	}

	private String execute(String signature, String action, Supplier<String> call) {
		try {
			Boolean available = mapper.available(signature);
			boolean posting = POST.equals(signature) || POSTING.equals(signature);
			require(available != null, posting ? "批量返工库存过账尚未启用，请核对数据库升级第568节"
					: "批量返工实物交接尚未启用，请核对数据库升级第567节");
			require(available, "当前服务缺少批量返工办理的数据库执行权限");
			return call.get();
		} catch (DataAccessException failure) {
			if (action == null) {
				throw new CheckedException("暂时无法核对批量返工实物交接，请重试", failure);
			}
			if (failure.getMostSpecificCause() instanceof PSQLException error && "P0001".equals(error.getSQLState())) {
				// 业务拒绝只回显数据库函数提供的主说明，避免泄露 SQL 上下文和参数。
				var response = error.getServerErrorMessage();
				String reason = response == null ? null : response.getMessage();
				if (!text(reason, MAX_EVIDENCE)) {
					reason = "原件、点交凭证或办理状态不符，请按原批准号核对";
				}
				throw new CheckedException(reason + "。动作号 " + action, failure);
			}
			throw new CheckedException("暂未确认本次办理，请查询原批准及同一动作号后恢复。动作号 " + action, failure);
		}
	}

	/** 只接收精确文本身份、原计量件数和有现场依据的完整核对命令。 */
	private Command normalized(String raw) {
		String invalid = "请提交本次动作号、原库存主键文本、正整数件数和实物交接凭证";
		require(raw != null && !raw.isBlank() && raw.length() <= MAX_DOCUMENT, invalid);
		Command command = decode(raw, Command.class, invalid);
		require(command != null && command.checks() != null && !command.checks().isEmpty()
				&& command.checks().size() <= MAX_STOCKS, "请核对原批准需要的1至50笔实际库存");
		String action = canonicalUuid(command.actionId(), "请保留首次办理的有效动作号");
		require(!NIL_UUID.equals(action), "请保留首次办理的有效动作号");
		var seen = new HashSet<String>();
		var checked = new ArrayList<Check>(command.checks().size());
		BigDecimal total = BigDecimal.ZERO;
		for (Check check : command.checks()) {
			require(check != null && id(check.stockId()) && seen.add(check.stockId()), "所选实物库存无效或重复");
			BigDecimal amount = quantity(check.quantity(), "请填写1至5000的正整数质检件数");
			String evidence = check.evidence() == null ? null : check.evidence().strip();
			require(evidence(evidence), "请扫码或填写1至500字的实际交接凭证");
			total = total.add(amount);
			checked.add(new Check(check.stockId(), amount.toPlainString(), evidence));
		}
		require(total.compareTo(MAX_QUANTITY) <= 0, "本次交接原件合计不得超过5000");
		return new Command(action, checked);
	}

	/** 查询和写入统一核定原批准、数量、原人员以及有序的接件与退回时间。 */
	private View verified(String raw, long taskId, String basis) {
		require(raw != null, INVALID);
		View view = decode(raw, View.class, INVALID);
		require(view != null && Long.toString(taskId).equals(view.taskId()) && basis.equals(view.basisId())
				&& view.state() != null && view.stocks() != null && view.stocks().size() <= MAX_STOCKS, INVALID);
		boolean held = view.state() == State.HELD || view.state() == State.RETURNED;
		boolean returned = view.state() == State.RETURNED;
		require(view.state() == State.STALE ? view.stocks().isEmpty() : !view.stocks().isEmpty(), INVALID);
		require(view.reason() == null || view.state() == State.STALE && text(view.reason(), MAX_EVIDENCE), INVALID);
		OffsetDateTime receivedAt = event(held, view.receivedBy(), view.receivedAt(), view.receiveActionId());
		OffsetDateTime returnedAt = event(returned, view.returnedBy(), view.returnedAt(), view.returnActionId());
		if (returned) {
			require(!returnedAt.isBefore(receivedAt) && !view.returnActionId().equals(view.receiveActionId()), INVALID);
		}
		var seen = new HashSet<String>();
		BigDecimal total = BigDecimal.ZERO;
		for (Stock stock : view.stocks()) {
			require(stock != null && id(stock.stockId()) && seen.add(stock.stockId()) && id(stock.reportId())
					&& text(stock.unit(), 100) && optional(stock.stockCode(), 200) && optional(stock.materialBatch(), 200)
					&& optional(stock.warehouseCode(), 200) && optional(stock.siteCode(), 200)
					&& stock.verificationMode() != null, INVALID);
			verifyEvidence(stock, held, returned);
			total = total.add(quantity(stock.quantity(), INVALID));
		}
		require(total.compareTo(MAX_QUANTITY) <= 0, INVALID);
		return view;
	}

	private void verifyEvidence(Stock stock, boolean held, boolean returned) {
		require(held ? evidence(stock.receivedEvidence()) : stock.receivedEvidence() == null, INVALID);
		require(returned ? evidence(stock.returnedEvidence()) : stock.returnedEvidence() == null, INVALID);
		if (stock.verificationMode() == VerificationMode.LABEL) {
			require(evidence(stock.verificationCode()) && stock.verificationCode().equals(stock.stockCode())
					&& (!held || stock.verificationCode().equals(stock.receivedEvidence()))
					&& (!returned || stock.verificationCode().equals(stock.returnedEvidence())), INVALID);
		} else {
			require(stock.verificationCode() == null, INVALID);
		}
	}

	private OffsetDateTime event(boolean happened, String actor, String time, String action) {
		if (!happened) {
			require(actor == null && time == null && action == null, INVALID);
			return null;
		}
		require(id(actor) && text(time, 40) && action != null && !NIL_UUID.equals(action)
				&& action.equals(canonicalUuid(action, INVALID)), INVALID);
		try {
			return OffsetDateTime.parse(time);
		} catch (DateTimeParseException failure) {
			throw new CheckedException(INVALID, failure);
		}
	}

	private String canonicalUuid(String value, String message) {
		require(value != null && value.length() == 36, message);
		try {
			String format = UUID.fromString(value).toString();
			require(format.equalsIgnoreCase(value), message);
			return format;
		} catch (IllegalArgumentException failure) {
			throw new CheckedException(message, failure);
		}
	}

	private boolean id(String value) {
		return value != null && ID.matcher(value).matches()
				&& (value.length() < MAX_ID.length() || value.compareTo(MAX_ID) <= 0);
	}

	private boolean text(String value, int maximum) {
		return value != null && !value.isBlank() && value.length() <= maximum
				&& value.chars().noneMatch(Character::isISOControl);
	}

	private boolean optional(String value, int maximum) {
		return value == null || text(value, maximum);
	}

	private boolean evidence(String value) {
		return value != null && !value.isBlank() && value.equals(value.strip()) && value.indexOf('\0') < 0
				&& value.codePointCount(0, value.length()) <= MAX_EVIDENCE;
	}

	private BigDecimal quantity(String value, String message) {
		require(value != null && value.length() <= 64 && QUANTITY.matcher(value).matches(), message);
		BigDecimal amount = new BigDecimal(value).stripTrailingZeros();
		require(amount.signum() > 0 && amount.scale() <= 0 && amount.compareTo(MAX_QUANTITY) <= 0, message);
		return amount;
	}

	private <T> T decode(String raw, Class<T> type, String message) {
		try {
			return JSON.readValue(raw, type);
		} catch (JsonProcessingException failure) {
			throw new CheckedException(message, failure);
		}
	}

	private String encode(List<?> payload) {
		try {
			return JSON.writeValueAsString(payload);
		} catch (JsonProcessingException failure) {
			throw new CheckedException("批量返工原实物点交正文无法保存", failure);
		}
	}

	private static void require(boolean condition, String message) {
		if (!condition) {
			throw new CheckedException(message);
		}
	}

	private record Scope(long tenant, String factory, String basis, long actor) {
	}

	/** 库存及证明主键只从当前服务生成；数据库仍按已批准原库存组核实。 */
	private record PostingIdentifiers(String stockId, String proofId, String resultStockId) {
	}
}
