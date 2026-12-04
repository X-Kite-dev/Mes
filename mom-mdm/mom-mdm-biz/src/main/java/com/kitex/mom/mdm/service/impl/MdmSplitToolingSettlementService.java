package com.kitex.mom.mdm.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mdm.dto.MdmSplitToolingUsageDTO;
import com.kitex.mom.mdm.dto.MdmToolingUsageLineDTO;
import com.kitex.mom.mdm.dto.MdmToolingUsageRequestDTO;
import com.kitex.mom.mdm.dto.MdmToolingUsageResultDTO;
import com.kitex.mom.mdm.entity.MdmToolingEntity;
import com.kitex.mom.mdm.entity.MdmToolingUsageLedgerEntity;
import com.kitex.mom.mdm.mapper.MdmToolingMapper;
import com.kitex.mom.mdm.mapper.MdmToolingUsageLedgerMapper;
import com.kitex.mom.mdm.service.MdmToolingService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/** 在同一个 MDM 事务内结算拆派用量，工序固定原号与派工变动原号各自幂等。 */
@Service
@RequiredArgsConstructor
public class MdmSplitToolingSettlementService {

	private final MdmToolingUsageLedgerMapper ledger;
	private final MdmToolingMapper tools;
	private final MdmToolingService toolingService;

	/**
	 * 按实际组织锁工序固定原号，先查首笔扣减与旧版派工流水，再结算仍应登记的用量。
	 * @param request MES 核验过的工序、派工及冻结工装用量
	 * @return 固定原单的实际承担派工，以及本派工变动用量回执
	 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public MdmSplitToolingUsageDTO.Receipt settle(MdmSplitToolingUsageDTO request) {
		Long tenant = TenantContextHolder.getTenantId();
		String factory = FactoryContextHolder.getFactoryCode();
		require(tenant != null && tenant > 0 && !TenantContextHolder.getTenantSkip() && validCode(factory)
				&& !Boolean.TRUE.equals(FactoryContextHolder.getFactorySkip()), "工装结算缺少实际租户或工厂");
		require(request != null && request.getOperationId() != null && request.getOperationId() > 0
				&& validCode(request.getArrangeCode()) && request.getPriorHolders() != null
				&& request.getPriorHolders().stream().allMatch(this::validCode), "拆派工装结算缺少原工序或派工");
		var variable = request.getVariableUsage();
		var fixed = request.getFixedUsage();
		require(validUsage(variable) && validUsage(fixed) && !fixed.isEmpty()
				&& Collections.disjoint(variable.keySet(), fixed.keySet()), "工装计量类型或用量不一致");

		String operationRequest = "MES_OP_FIXED:" + request.getOperationId();
		ledger.lockConsumption(tenant, factory, operationRequest);
		String dispatchRequest = "MES_FINISH:" + request.getArrangeCode();
		ledger.lockConsumption(tenant, factory, dispatchRequest);
		var history = history(request, tenant, factory, operationRequest);
		String owner = request.getArrangeCode();
		String source = operationRequest;
		if (!history.isEmpty()) {
			source = history.get(0).getRequestId();
			owner = history.get(0).getBusinessCode();
			verifyFixed(history, source, owner, operationRequest, fixed);
		}
		// 已归还且本地记有正数的旧派工必须能指回旧正数原单，不能用一张新单掩盖账实差异。
		if (request.isRecoverReleased() && request.getPriorHolders().contains(request.getArrangeCode())) {
			require(!history.isEmpty() && dispatchRequest.equals(source),
					"旧派工已登记固定实扣但缺少一致的 MDM 原单，请核实历史流水");
		}
		// 两组用量可能与别的工序交叉。一次按实物码顺序取锁，再调用原有台账服务写账。
		var codes = new TreeSet<>(variable.keySet());
		codes.addAll(fixed.keySet());
		tools.selectList(new LambdaQueryWrapper<MdmToolingEntity>()
				.eq(MdmToolingEntity::getTenantId, tenant).eq(MdmToolingEntity::getFactoryCode, factory)
				.in(MdmToolingEntity::getToolingCode, codes).orderByAsc(MdmToolingEntity::getToolingCode)
				.last("FOR UPDATE"));
		if (source.equals(operationRequest)) {
			consume(source, "MES_OPERATION_FIXED", owner, fixed);
		}
		// 旧 MES 在一张完工原单合记两种用量。重试必须核完整旧单，不能把其中的固定行再扣一次。
		Map<String, BigDecimal> original = new HashMap<>(variable);
		if (source.equals(dispatchRequest)) {
			original.putAll(fixed);
		}
		if (request.isRecoverReleased() && !variable.isEmpty()) {
			var prior = ledger.selectCount(new LambdaQueryWrapper<MdmToolingUsageLedgerEntity>()
					.eq(MdmToolingUsageLedgerEntity::getTenantId, tenant)
					.eq(MdmToolingUsageLedgerEntity::getFactoryCode, factory)
					.eq(MdmToolingUsageLedgerEntity::getRequestId, dispatchRequest));
			require(prior > 0, "已完工派工缺少变动用量原流水，不能重建历史扣账");
		}
		var receipts = consume(dispatchRequest, "MES_TASK_FINISH", request.getArrangeCode(), original);
		var variableReceipts = receipts.stream().filter(row -> variable.containsKey(row.getToolingCode())).toList();
		return new MdmSplitToolingUsageDTO.Receipt(request.getArrangeCode(), owner, source, Map.copyOf(fixed),
				variableReceipts);
	}

	/** 低余寿扫码时核实固定用量是否已有一笔真实流水，读取不占用余寿。 */
	@Transactional(readOnly = true)
	public boolean alreadyCharged(MdmSplitToolingUsageDTO request) {
		Long tenant = TenantContextHolder.getTenantId();
		String factory = FactoryContextHolder.getFactoryCode();
		require(tenant != null && tenant > 0 && !TenantContextHolder.getTenantSkip() && validCode(factory)
				&& !Boolean.TRUE.equals(FactoryContextHolder.getFactorySkip()), "核对工装流水缺少实际组织");
		require(request != null && request.getOperationId() != null && request.getOperationId() > 0
				&& validUsage(request.getFixedUsage()) && !request.getFixedUsage().isEmpty()
				&& request.getPriorHolders() != null && request.getPriorHolders().stream().allMatch(this::validCode),
				"核对固定工装缺少原工序或实物");
		String key = "MES_OP_FIXED:" + request.getOperationId();
		var rows = history(request, tenant, factory, key);
		if (rows.isEmpty()) {
			return false;
		}
		verifyFixed(rows, rows.get(0).getRequestId(), rows.get(0).getBusinessCode(), key, request.getFixedUsage());
		return true;
	}

	private List<MdmToolingUsageLedgerEntity> history(MdmSplitToolingUsageDTO request, Long tenant,
			String factory, String operationRequest) {
		var legacyRequests = new HashSet<String>();
		request.getPriorHolders().forEach(code -> legacyRequests.add("MES_FINISH:" + code));
		var requestIds = new TreeSet<>(legacyRequests);
		requestIds.add(operationRequest);
		var rows = ledger.selectList(new LambdaQueryWrapper<MdmToolingUsageLedgerEntity>()
				.eq(MdmToolingUsageLedgerEntity::getTenantId, tenant)
				.eq(MdmToolingUsageLedgerEntity::getFactoryCode, factory)
				.in(MdmToolingUsageLedgerEntity::getRequestId, requestIds)
				.in(MdmToolingUsageLedgerEntity::getToolingCode, request.getFixedUsage().keySet()));
		String payer = request.getRecordedLegacyPayer();
		if (payer != null) {
			String original = "MES_FINISH:" + payer;
			require(legacyRequests.contains(original) && !rows.isEmpty()
					&& rows.stream().allMatch(row -> original.equals(row.getRequestId())),
					"旧派工已登记固定实扣但缺少一致的 MDM 原单，请核实历史流水");
		}
		return rows;
	}

	/** 任一实物出现多笔固定扣账、其他原单类型或改量时，将完整原账保留给实施人员核查。 */
	private void verifyFixed(List<MdmToolingUsageLedgerEntity> history, String source, String owner,
			String operationRequest, Map<String, BigDecimal> fixed) {
		require(validCode(owner), "原工装流水缺少承担派工");
		boolean shared = operationRequest.equals(source);
		require(shared || ("MES_FINISH:" + owner).equals(source), "旧工装流水与派工原号不符");
		var seen = new HashSet<String>();
		for (var row : history) {
			BigDecimal expected = fixed.get(row.getToolingCode());
			require(source.equals(row.getRequestId()) && owner.equals(row.getBusinessCode())
					&& (shared ? "MES_OPERATION_FIXED" : "MES_TASK_FINISH").equals(row.getBusinessType())
					&& seen.add(row.getToolingCode()) && row.getUsage() != null && expected != null
					&& row.getUsage().compareTo(expected) == 0, "固定工装已有多笔扣减或与冻结用量不符，请核对 MDM 原单");
		}
		require(seen.equals(fixed.keySet()), "固定工装原单缺少部分实物，请核对原流水");
	}

	private List<MdmToolingUsageResultDTO> consume(String requestId, String type, String owner,
			Map<String, BigDecimal> amounts) {
		if (amounts.isEmpty()) {
			return List.of();
		}
		var lines = new ArrayList<MdmToolingUsageLineDTO>();
		amounts.forEach((code, quantity) -> {
			var line = new MdmToolingUsageLineDTO();
			line.setToolingCode(code);
			line.setUsage(quantity);
			lines.add(line);
		});
		var command = new MdmToolingUsageRequestDTO();
		command.setRequestId(requestId);
		command.setBusinessType(type);
		command.setBusinessCode(owner);
		command.setLines(lines);
		return toolingService.consumeLife(command);
	}

	private boolean validUsage(Map<String, BigDecimal> usage) {
		return usage != null && usage.entrySet().stream().allMatch(e -> validCode(e.getKey())
				&& e.getValue() != null && e.getValue().signum() > 0
				&& e.getValue().stripTrailingZeros().scale() <= 6
				&& e.getValue().precision() - e.getValue().scale() <= 14);
	}

	private boolean validCode(String code) {
		return code != null && !code.isBlank() && code.equals(code.trim()) && code.length() <= 100;
	}

	private void require(boolean condition, String message) {
		if (!condition) {
			throw new CheckedException(message);
		}
	}
}
