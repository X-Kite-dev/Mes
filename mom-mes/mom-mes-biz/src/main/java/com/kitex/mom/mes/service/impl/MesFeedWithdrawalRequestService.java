package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.service.MomUser;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.dto.MesFeedWithdrawalDTO.Receipt;
import com.kitex.mom.mes.dto.MesFeedWithdrawalDTO.Registration;
import com.kitex.mom.mes.dto.MesFeedWithdrawalDTO.Review;
import com.kitex.mom.mes.dto.MesFeedWithdrawalDTO.Submit;
import com.kitex.mom.mes.mapper.MesFeedWithdrawalRequestMapper;
import com.kitex.mom.mes.service.MesWarehouseFeedBirthService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/** 管理原投料撤料、本人取消、异岗实物复核及库存入账回执。待复核申请不预扣投料余额。 */
@Service
@RequiredArgsConstructor
public class MesFeedWithdrawalRequestService {

	/** 只将本节已定义的拒绝原因反馈给办理人，底层数据库错误交由统一处理。 */
	private static final Map<String, String> SOURCE_ERRORS = Map.ofEntries(
			Map.entry("P4251", "所选出库流水、原库存或投料原凭证未能在当前工厂对应"),
			Map.entry("P4252", "投料原量、单位或所选来源凭证已变化"),
			Map.entry("P4253", "原投料或原库存的库位、属性、质量、有效期或结存状态需复核"),
			Map.entry("P4254", "原线边库存的签收凭证缺失或已经冲销"),
			Map.entry("P4255", "撤料数量超过这笔出库流水可证明的未耗量，或原投料数量待核"),
			Map.entry("P4256", "按序列号管理的物料须按原码整件撤料"),
			Map.entry("P4261", "实际耗量超过扣除已撤原料后的可用量"),
			Map.entry("P4262", "请由其他复核员核对原实物、数量和办理意见"),
			Map.entry("P4263", "原投料已消耗、实物核对不符或原库存已变化，本次未入账"),
			Map.entry("P4264", "该申请已有办理结果，请查看原回执"),
			Map.entry("P4960", "请核对原槽位和原出库流水，已安装的组件须先拆件再撤料"));

	private final MesFeedWithdrawalRequestMapper requests;
	private final MesWarehouseFeedBirthService births;
	private final MesActualFactoryAccessService access;
	private final MesPhysicalTransformCodec codec;

	/**
	 * 提交原出库来源的撤料数量。同一原号须由同一人携带相同正文重试；
	 * 已登记时直接返回原状态，即使此后生产已继续消耗或库存属性已变更。
	 */
	@Transactional(rollbackFor = Exception.class)
	public Receipt submit(long feedId, long flowId, Submit command) {
		long tenant = TenantContextHolder.getTenantId();
		String factory = access.require("write");
		MomUser actor = actor();
		require(command != null && command.requestId() != null && feedId > 0 && flowId > 0
				&& Long.toString(tenant).equals(command.expectedTenantId())
				&& factory.equals(command.expectedFactoryCode()), "撤料申请的工厂、租户或来源已变化，请重读原凭证");
		require(command.sourceFingerprint() != null && command.sourceFingerprint().matches("[0-9a-f]{64}"),
				"缺少所选投料来源的原凭证指纹");
		String reason = command.reason() == null ? "" : command.reason().strip();
		require(!reason.isEmpty() && reason.length() <= 500, "请填写不超过500字的撤料原因");
		BigDecimal quantity = codec.quantity(command.quantity(), false, "撤料数量").stripTrailingZeros();
		String key = command.requestId().toString();
		requests.lockRequest("MES_FEED_WITHDRAW:" + tenant + ":" + factory + ":" + key);
		Receipt replay = requests.original(tenant, factory, key);
		if (replay != null) {
			require(replay.applicantId().equals(actor.getId().toString()) && replay.feedId().equals(Long.toString(feedId))
					&& replay.outflowId().equals(Long.toString(flowId)) && replay.sourceFingerprint().equals(command.sourceFingerprint())
					&& new BigDecimal(replay.quantity()).compareTo(quantity) == 0 && replay.reason().equals(reason),
					"该撤料请求号已用于另一份申请");
			return replay;
		}

		var proof = births.evidence(feedId);
		var source = proof.sources().stream().filter(line -> Objects.equals(line.getOutflowId(), flowId)).findFirst()
				.orElseThrow(() -> new CheckedException("原投料缺少所选出库流水的出生凭证"));
		require(command.sourceFingerprint().equals(source.getEvidenceFingerprint()), "所选出库来源与打开时不一致");
		var row = new Registration(IdWorker.getId(), key, tenant, factory, feedId, flowId,
				source.getEvidenceFingerprint(), quantity, reason, actor.getId(), actor.getUsername());
		try {
			require(requests.register(row) == 1, "这笔原出库流水已有待复核申请，请查原申请");
		}
		catch (DataAccessException failure) {
			throw businessFailure(failure);
		}
		return readOriginal(tenant, factory, key, feedId, flowId);
	}

	/** 按当前真实组织、原投料与可选出库流水续读申请记录，最后一条的主键用于加载更早申请。 */
	public List<Receipt> history(long feedId, Long flowId, Long before) {
		return requests.history(TenantContextHolder.getTenantId(), access.require("read"), feedId, flowId, before);
	}

	/** 原申请人取消待复核申请；相同取消重试回读已取消原件。 */
	@Transactional(rollbackFor = Exception.class)
	public Receipt cancel(long feedId, long flowId, UUID requestId) {
		long tenant = TenantContextHolder.getTenantId();
		String factory = access.require("write");
		MomUser actor = actor();
		String key = requestId.toString();
		requests.lockRequest("MES_FEED_WITHDRAW:" + tenant + ":" + factory + ":" + key);
		Receipt receipt = readOriginal(tenant, factory, key, feedId, flowId);
		require(receipt.applicantId().equals(actor.getId().toString()), "只能取消本人提出的撤料申请");
		if ("CANCELLED".equals(receipt.status())) {
			return receipt;
		}
		require(requests.cancel(tenant, factory, feedId, flowId, key, actor.getId(), actor.getUsername()) == 1,
				"申请状态已变化，请重新读取");
		return readOriginal(tenant, factory, key, feedId, flowId);
	}

	/** 复核员在当前可办理工厂按原申请翻查待办，排除本人申请。 */
	public List<Receipt> pendingReviews(Long before) {
		return requests.pendingReviews(TenantContextHolder.getTenantId(), access.require("write"), actor().getId(), before);
	}

	/** 异岗按实点数量恢复原库存或登记驳回；相同原申请与相同复核结果可安全重试。 */
	@Transactional(rollbackFor = Exception.class)
	public Receipt review(long feedId, long flowId, UUID requestId, Review command) {
		long tenant = TenantContextHolder.getTenantId();
		String factory = access.require("write");
		MomUser reviewer = actor();
		require(command != null && Long.toString(tenant).equals(command.expectedTenantId())
				&& factory.equals(command.expectedFactoryCode()), "工厂或租户已变化，请重开原申请");
		boolean post = "POSTED".equals(command.outcome());
		require(post || "REJECTED".equals(command.outcome()), "请选择确认入账或驳回");
		String note = command.note() == null ? "" : command.note().strip();
		require(!note.isEmpty() && note.length() <= 500, "请填写不超过500字的复核意见");
		require(post || (command.countedQuantity() == null && command.observedCode() == null), "驳回不登记实点凭证");
		BigDecimal quantity = post ? codec.quantity(command.countedQuantity(), false, "实点数量") : null;
		try {
			String status = requests.review(tenant, factory, feedId, flowId, requestId.toString(), reviewer.getId(),
					reviewer.getUsername(), command.outcome(), quantity, command.observedCode(), note, IdWorker.getId());
			require(command.outcome().equals(status), "尚未收到原申请复核结果");
		}
		catch (DataAccessException failure) {
			throw businessFailure(failure);
		}
		return readOriginal(tenant, factory, requestId.toString(), feedId, flowId);
	}

	/** 只公开本模块已定义且可由岗位人员处理的数据库拒绝原因。 */
	private RuntimeException businessFailure(DataAccessException failure) {
		if (failure.getMostSpecificCause() instanceof SQLException sql && sql.getSQLState() != null) {
			String reason = SOURCE_ERRORS.get(sql.getSQLState());
			if (reason != null) {
				return new CheckedException(reason);
			}
		}
		return failure;
	}

	private Receipt readOriginal(long tenant, String factory, String key, long feedId, long flowId) {
		Receipt row = requests.original(tenant, factory, key);
		require(row != null && row.feedId().equals(Long.toString(feedId)) && row.outflowId().equals(Long.toString(flowId)),
				"当前投料来源下未找到这份撤料申请");
		return row;
	}

	private MomUser actor() {
		MomUser user = SecurityUtils.getUser();
		require(user != null && user.getId() != null && user.getId() > 0 && user.getUsername() != null
				&& !user.getUsername().isBlank(), "请使用实名账号办理撤料申请");
		return user;
	}
}
