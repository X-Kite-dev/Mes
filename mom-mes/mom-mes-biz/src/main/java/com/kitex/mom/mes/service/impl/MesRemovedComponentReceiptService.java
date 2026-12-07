package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.dto.MesRemovedComponentReceipt;
import com.kitex.mom.mes.entity.MesCaseDispositionReceiptEntity;
import com.kitex.mom.mes.entity.MesInventoryQualityCaseEntity;
import com.kitex.mom.mes.mapper.MesRemovedComponentReceiptMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.SQLException;
import java.util.function.Supplier;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/**
 * 按实物扫码接收返工旧件，沿MES原实耗和隔离位置登记质量库存案件。
 */
@Service
@RequiredArgsConstructor
public class MesRemovedComponentReceiptService {

	private final MesActualFactoryAccessService access;
	private final MesRemovedComponentReceiptMapper receipts;
	private final MesPhysicalTransformCodec codec;
	private final ObjectMapper json;

	/**
	 * 双码查同厂旧件，返回原物料、隔离位置及是否已收件。查无唯一原件时拒绝。
	 * @param scan 原隔离标签和原组件实扫序列号
	 * @return 现行收件状态和确认前的实名范围
	 */
	public JsonNode preview(MesRemovedComponentReceipt.Scan scan) {
		Owner owner = owner();
		Scan codes = codes(scan);
		return receipt(owner, () -> preview(owner, codes));
	}

	/**
	 * 归属不变且仍是原件时确认实物接收。换件人员不能签收自己的首次交接。
	 * @param command 实扫旧件和原预览的工厂、人员及换件主键
	 * @return 首次收件或同件已有的永久凭证
	 */
	@Transactional(rollbackFor = Exception.class)
	public JsonNode receive(MesRemovedComponentReceipt.Confirm command) {
		Owner owner = owner();
		assertOwner(owner, command);
		Scan codes = codes(command.scan());
		long swapId = codec.id(command.swapId());
		return receipt(owner, () -> {
			String result = receipts.receive(owner.tenant(), owner.factory(), owner.actor(),
					owner.account(), swapId, codes.label(), codes.serial());
			return receipts.qualityInstalled() ? preview(owner, codes) : result;
		});
	}

	/**
	 * 重新核对已经实际收件的双码，登记或取回同一个MES隔离库存案件。
	 * @param command 原预览工厂、人员、实物双码和换件身份
	 * @return 可继续登记QMS案件的当前实物凭证
	 */
	@Transactional(rollbackFor = Exception.class)
	public JsonNode openQualityCase(MesRemovedComponentReceipt.Confirm command) {
		Owner owner = owner();
		assertOwner(owner, command);
		require(receipts.qualityInstalled(), "请先安装 V4 第501节返工旧件质量处置");
		Scan codes = codes(command.scan());
		long swapId = codec.id(command.swapId());
		return receipt(owner, () -> {
			Long caseId = receipts.openQuality(owner.tenant(), owner.factory(), owner.actor(), owner.account(),
					swapId, codes.label(), codes.serial(), IdWorker.getId(), IdWorker.getId(), IdWorker.getId());
			require(caseId != null, "未取得原旧件MES案件");
			return preview(owner, codes);
		});
	}

	/**
	 * 沿真实案件、库存和流水核实旧件是完整一件。签名对账调用也复用已固定的案件组织。
	 * @param qualityCase 当前同厂的原MES隔离案件
	 */
	public void validateOrigin(MesInventoryQualityCaseEntity qualityCase) {
		Long swap = receipts.caseSwap(qualityCase.getTenantId(), qualityCase.getFactoryCode(), qualityCase.getId());
		require(swap != null, "旧件隔离案件缺完整真实收件和库存流水");
		qualityCase.setRemovedComponentSwapId(swap);
		qualityCase.setIndivisible(true);
	}

	/**
	 * 只在真实库存扣减的本地事务登记原出流和可选放行库存入流。
	 * @param disposition 已写入的MES原实物处置回执
	 */
	@Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
	public void dispositionFlows(MesCaseDispositionReceiptEntity disposition) {
		require(receipts.dispositionFlows(disposition.getTenantId(), disposition.getFactoryCode(),
				disposition.getId(), IdWorker.getId(), IdWorker.getId()), "旧件处置库存流水未提交");
	}

	private String preview(Owner owner, Scan codes) {
		return receipts.qualityInstalled()
				? receipts.qualityPreview(owner.tenant(), owner.factory(), codes.label(), codes.serial())
				: receipts.preview(owner.tenant(), owner.factory(), codes.label(), codes.serial());
	}

	/** 确认阶段校验原预览的实名范围，禁止重新选择工厂后静默过账。 */
	private void assertOwner(Owner owner, MesRemovedComponentReceipt.Confirm command) {
		require(command != null && Long.toString(owner.tenant()).equals(command.expectedTenantId())
				&& owner.factory().equals(command.expectedFactoryCode())
				&& Long.toString(owner.actor()).equals(command.expectedActorUserId()), "旧件操作的工厂或人员已变化，请重新扫码核对");
	}

	private Owner owner() {
		String factory = access.require("write");
		require(receipts.installed(), "返工旧件收件需要 V4 第500节");
		var user = SecurityUtils.getUser();
		return new Owner(TenantContextHolder.getTenantId(), factory, user.getId(), user.getUsername());
	}

	private Scan codes(MesRemovedComponentReceipt.Scan scan) {
		require(scan != null, "须扫描原隔离标签和旧件码");
		return new Scan(codec.code(scan.isolationLabel(), "隔离标签", 100), codec.code(scan.oldSerial(), "旧件码", 200));
	}

	/** 只向岗位展示本业务预检提示，未知数据库错误走原全局错误处理。 */
	private JsonNode receipt(Owner owner, Supplier<String> query) {
		try {
			String raw = query.get();
			JsonNode document = raw == null ? null : json.readTree(raw);
			require(document instanceof ObjectNode, "原换件收件凭证缺失");
			ObjectNode result = (ObjectNode) document;
			result.put("tenantId", Long.toString(owner.tenant()));
			result.put("factoryCode", owner.factory());
			result.put("actorUserId", Long.toString(owner.actor()));
			return result;
		}
		catch (JsonProcessingException e) {
			throw new CheckedException("原换件收件凭证无法读取");
		}
		catch (RuntimeException e) {
			for (Throwable cause = e; cause != null; cause = cause.getCause()) {
				if (cause instanceof SQLException sql && "P5000".equals(sql.getSQLState())) {
					throw new CheckedException(sql.getMessage());
				}
			}
			throw e;
		}
	}

	/** 当前已验权的真实工厂和实名操作人。 */
	private record Owner(long tenant, String factory, long actor, String account) {
	}

	/** 已按现场标识合同校验长度且保留原文的双码。 */
	private record Scan(String label, String serial) {
	}

}
