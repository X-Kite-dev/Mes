package com.kitex.mom.mes.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mdm.support.MdmPhysicalTransformStandardCodec;
import com.kitex.mom.mes.dto.MesPhysicalTransformDTO;
import com.kitex.mom.mes.dto.MesPhysicalTransformReleasedSourceDTO.ArrangeOption;
import com.kitex.mom.mes.dto.MesPhysicalTransformReleasedSourceDTO.ArrangeOptions;
import com.kitex.mom.mes.dto.MesPhysicalTransformSourceBundleDTO;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesWarehouseLiveStockEntity;
import com.kitex.mom.mes.mapper.MesPhysicalTransformReleasedSourceMapper;
import com.kitex.mom.mes.mapper.MesPhysicalTransformReleasedSourceMapper.TargetRow;
import com.kitex.mom.mes.mapper.MesPhysicalTransformSourceLockMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/**
 * 完整放行子库存再次转换的来源读取及冻结。
 * 质量放行出生和目标派工分别核实，原库存没有生产报工时仍保留空报工身份。
 */
@Service
@RequiredArgsConstructor
public class MesPhysicalTransformReleasedSourceService {

	public static final String SOURCE_VERSION = "MES_PHYSICAL_TRANSFORM_RELEASE_SOURCE_V1";

	private static final int MAX_SNAPSHOT = 16 * 1024 * 1024;
	private static final int MAX_CONTRACT = 4 * 1024 * 1024;
	private static final int PAGE_SIZE = 20;
	private static final String OPERATE = "@pms.hasPermission('mes_physicalTransform_operate')";

	private final MesPhysicalTransformReleasedSourceMapper mapper;
	private final MesPhysicalTransformSourceLockMapper sourceLocks;
	private final MesPhysicalTransformSourceScopeLock scope;
	private final MesPhysicalTransformPolicyValidator policies;
	private final MesPhysicalTransformEngineeringFreezeService engineering;
	private final MesPhysicalTransformCodec codec;
	private final MesActualFactoryAccessService factoryAccess;

	/**
	 * 查看当前实名、租户和实际工厂下的原放行库存及目标工程全文，返回后释放短锁。
	 *
	 * @param stockId 实际放行子库存 ID
	 * @param targetArrangeId 实际目标派工 ID
	 * @return 供请求引用的一个来源观察及原文指纹
	 */
	@Transactional(rollbackFor = Exception.class)
	@PreAuthorize(OPERATE)
	public MesPhysicalTransformSourceBundleDTO observe(String stockId, String targetArrangeId) {
		return read(stockId, targetArrangeId, null, identity("read"));
	}

	/**
	 * 在现有原号事务内重读真实出生和同厂目标派工。调用方继续校验原指纹、占用和本次提交。
	 *
	 * @param stockId 实际放行子库存 ID
	 * @param targetArrangeId 原指令选定的实际派工 ID
	 * @param expectedReleaseId 原指令固定的正式质量放行回执 ID
	 * @return 重新锁读的实际来源观察
	 */
	@Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
	public MesPhysicalTransformSourceBundleDTO lockAndRead(String stockId, String targetArrangeId, String expectedReleaseId) {
		codec.id(expectedReleaseId);
		return read(stockId, targetArrangeId, expectedReleaseId, identity("write"));
	}

	/**
	 * 向操作人提供当前放行库存可选的原派工。PAD 可传实际工位或派工 ID 精确筛选。
	 *
	 * @param stockId 实际放行子库存 ID
	 * @param keyword 派工号或生产工单号片段，可空
	 * @param page 候选页码，从一开始
	 * @param targetArrangeId 已选派工 ID，可空
	 * @param worksiteCode 当前实际开工工位，可空
	 * @return 当前页符合原工程、原生单位及实物对象的派工
	 */
	@Transactional(rollbackFor = Exception.class)
	@PreAuthorize(OPERATE)
	public ArrangeOptions candidates(String stockId, String keyword, int page, String targetArrangeId, String worksiteCode) {
		var caller = identity("read");
		Long stock = codec.id(stockId);
		Long arrange = targetArrangeId == null ? null : codec.id(targetArrangeId);
		String query = keyword == null || keyword.isBlank() ? null : codec.code(keyword.strip(), "派工搜索词", 100);
		String worksite = worksiteCode == null ? null : codec.code(worksiteCode, "实际工位", 100);
		require(page >= 1 && page <= Integer.MAX_VALUE / PAGE_SIZE, "派工候选页码不在有效范围");
		ensureReady(caller);
		var evidence = releaseEvidence(caller, stock, null);
		requireUnclaimed(caller, stockId, evidence);
		var origin = evidence.origin();
		var candidates = mapper.candidates(caller.tenant(), caller.factory(), origin.path("materialCode").textValue(),
				query, arrange, worksite, PAGE_SIZE + 1, (page - 1) * PAGE_SIZE);
		var options = new ArrayList<ArrangeOption>();
		for (var row : candidates.subList(0, Math.min(candidates.size(), PAGE_SIZE))) {
			try {
				var target = targetProof(row, evidence, caller);
				options.add(new ArrangeOption(row.getArrangeId().toString(), row.getArrangeCode(), row.getTaskId().toString(),
						row.getTaskCode(), row.getProduceTaskId().toString(), row.getProduceTaskCode(), row.getProcessCode(),
						row.getRouteNodeCode(), row.getWorksiteCode(), row.getMaterialCode(), target.policy().getInputUnit(),
						target.policy().getVersion(), target.policy().getOperationType()));
			} catch (CheckedException | IllegalArgumentException invalidCandidate) {
				// 旧派工可能没有转换标准或冻结的是另一种物体。精确读另行解释其阻断原因。
			}
		}
		return new ArrangeOptions(List.copyOf(options), page, candidates.size() > PAGE_SIZE);
	}

	/**
	 * 锁次序为实际工厂域、目标父工单和工序派工、精确放行库存；在读出后才形成来源指纹。
	 */
	private MesPhysicalTransformSourceBundleDTO read(String stockId, String arrangeId, String expectedRelease, Identity caller) {
		Long stockKey = codec.id(stockId);
		Long arrangeKey = codec.id(arrangeId);
		ensureReady(caller);
		var found = mapper.target(caller.tenant(), caller.factory(), arrangeKey);
		require(found.size() == 1, "目标派工在当前工厂缺失、未实际开工或归属不唯一");
		scope.task(caller.tenant(), caller.factory(), found.get(0).getTaskCode());
		var locked = mapper.lockedTarget(caller.tenant(), caller.factory(), arrangeKey);
		require(locked.size() == 1 && Objects.equals(found.get(0).getTaskId(), locked.get(0).getTaskId()),
				"目标派工取锁时工单改变，不能改用另一生产任务");
		var stock = sourceLocks.stock(caller.tenant(), caller.factory(), stockKey);
		require(stock != null, "原放行库存在当前实际工厂不可用，请先核对原件");
		var release = releaseEvidence(caller, stockKey, expectedRelease);
		if (expectedRelease == null) {
			requireUnclaimed(caller, stockId, release);
		}
		verifyStock(stock, release);
		var target = targetProof(locked.get(0), release, caller);
		return bundle(caller, stockId, release, target);
	}

	/**
	 * 只在建立新观察时拒绝现有转换占用。同原号执行依旧沿自身永久占用复核。
	 */
	private void requireUnclaimed(Identity caller, String stockId, ReleaseEvidence release) {
		require(Boolean.FALSE.equals(mapper.activelyClaimed(caller.tenant(), caller.factory(), stockId,
						release.origin().path("identifier").textValue())),
				"放行库存或该实物标识已有活动转换占用，请核对已有原号");
	}

	/**
	 * 使用共同来源写域和专用数据库守卫；缺部署时读取旧原号的其他入口仍独立可用。
	 */
	private void ensureReady(Identity caller) {
		require(Boolean.TRUE.equals(mapper.installed()) && Boolean.TRUE.equals(mapper.ready()),
				"放行实物再次转换的来源与入账守卫尚未完整部署");
		scope.acquire(caller.tenant(), caller.factory());
	}

	/**
	 * 完整出生和分配由数据库重建；只接受仍保留出生全量且无其他正式动作的子库存。
	 */
	private ReleaseEvidence releaseEvidence(Identity caller, Long stockId, String expectedReceipt) {
		String raw = mapper.releasedSource(caller.tenant(), caller.factory(), stockId);
		require(raw != null, "库存缺已核真质量放行来源，或整份库存已有占用、交仓、供料或其他动作");
		var origin = (ObjectNode) codec.objectDocument(raw, MAX_SNAPSHOT);
		var shares = origin.remove("shares");
		codec.id(origin.path("qualityCaseId").textValue());
		String receiptId = origin.path("qualityReleaseReceiptId").textValue();
		codec.id(receiptId);
		codec.id(origin.path("birthFlowId").textValue());
		codec.id(origin.path("outputId").textValue());
		codec.id(origin.path("executionId").textValue());
		codec.code(origin.path("identifier").textValue(), "实际放行实物标识", 255);
		codec.code(origin.path("materialCode").textValue(), "实际放行物料", 100);
		codec.code(origin.path("unit").textValue(), "实际放行库存单位", 100);
		require(shares != null && shares.isArray() && !shares.isEmpty() && shares.size() <= 50,
				"实际放行回执缺完整原投入分配");
		var parent = codec.releasedParent(origin);
		if (parent != null) {
			codec.verifyReleasedAncestry(parent);
			var direct = shares.get(0);
			require(shares.size() == 1 && direct.isObject() && direct.path("sourceReportId").isNull()
					&& direct.path("sourceStockId").asText("").equals(parent.sourceStockId())
					&& direct.path("sourceUnit").asText("").equals(parent.unit())
					&& direct.path("qualityOriginCaseId").asText("").equals(parent.qualityOriginCaseId())
					&& direct.path("qualityReleaseReceiptId").asText("").equals(parent.qualityReleaseReceiptId())
					&& direct.path("sourceBirthFlowId").asText("").equals(parent.sourceBirthFlowId()),
					"后继放行分配与上一层真实投入不一致");
			codec.id(direct.path("outFlowId").textValue());
		}
		require(stockId.toString().equals(origin.path("stockId").textValue())
						&& (expectedReceipt == null || expectedReceipt.equals(receiptId)),
				"放行回执不属于该精确库存或与原指令固定回执不同");
		BigDecimal born = codec.quantity(origin.path("quantity").textValue(), false, "原放行出生量");
		BigDecimal available = codec.quantity(origin.path("availableQuantity").textValue(), false, "当前实物可用量");
		require(born.compareTo(available) == 0, "再次转换只接受仍保留原出生全量的放行库存");
		String objectType = origin.path("objectType").textValue();
		require(objectType != null && Set.of("BATCH", "SN", "TRAVELER").contains(objectType)
						&& (!"SN".equals(objectType) || BigDecimal.ONE.compareTo(available) == 0),
				"本次放行源不是可重新转换的完整批次、流转对象或单件");
		return new ReleaseEvidence(origin, shares, available);
	}

	/**
	 * 锁定的实际库存实体必须仍是该次质量放行的精确子行，禁止生成替代报工根。
	 */
	private void verifyStock(MesWarehouseLiveStockEntity stock, ReleaseEvidence release) {
		var origin = release.origin();
		require(stock.getSourceReportId() == null && stock.getSourceUnqualifiedReportId() == null
						&& stock.getPhysicalTransformOutputId() == null
						&& Objects.equals(stock.getQualityOriginCaseId(), codec.id(origin.path("qualityCaseId").textValue()))
						&& Objects.equals(stock.getQualityReleaseReceiptId(), codec.id(origin.path("qualityReleaseReceiptId").textValue()))
						&& Objects.equals(stock.getMatCode(), origin.path("materialCode").textValue())
						&& Objects.equals(stock.getMatUnit(), origin.path("unit").textValue())
						&& Objects.equals(stock.getMatBarcode(), origin.path("identifier").textValue())
						&& stock.getNum() != null && stock.getNum().compareTo(release.available()) == 0,
				"同一放行库存行的正式出生、物料、标识或现存量不一致");
	}

	/**
	 * 仅用实际派工原冻结工程，核对目标的物料、计量单位、对象、稳定节点和工单路线原文。
	 */
	private TargetProof targetProof(TargetRow row, ReleaseEvidence release, Identity caller) {
		var origin = release.origin();
		require(Objects.equals(row.getMaterialCode(), origin.path("materialCode").textValue()),
				"目标派工的产品物料与实际放行实物不同");
		var arrange = new MesTaskArrangeEntity().setFactoryCode(caller.factory()).setMatCode(row.getMaterialCode())
				.setRouteCode(row.getProcessCode()).setSourceRouteNodeCode(row.getRouteNodeCode())
				.setExecutionTemplateId(row.getExecutionTemplateId()).setExecutionTemplateVersion(row.getExecutionTemplateVersion())
				.setExecutionTemplateCode(row.getExecutionTemplateCode()).setExecutionPolicySnapshot(row.getExecutionPolicySnapshot())
				.setReportMode(row.getReportMode());
		arrange.setTenantId(caller.tenant());
		String configuration = policies.readFrozen(arrange).getConfigurationJson();
		require(!MesPhysicalTransformPolicyValidator.NONE.equals(configuration), "目标派工未冻结实物转换工程");
		var policy = codec.previewPolicy(configuration);
		boolean joint = MesPhysicalTransformCodec.POLICY_VERSION_V2.equals(policy.getVersion());
		require("SPLIT".equals(policy.getOperationType()) || (!joint && "REBATCH".equals(policy.getOperationType())),
				"放行库存再次转换只支持已落地的拆分或同物料换批");
		require(Objects.equals(policy.getInputUnit(), origin.path("unit").textValue())
						&& Objects.equals(policy.getInputObjectType(), origin.path("objectType").textValue()),
				"目标冻结工程的投入物体或原生计量单位与实际放行库存不一致");
		var standard = engineering.readFrozen(arrange, configuration);
		var content = MdmPhysicalTransformStandardCodec.verifyFrozen(standard);
		var dependencies = codec.objectDocument(content.path("dependencySnapshot").textValue(), MAX_CONTRACT);
		String process = codec.code(row.getProcessCode(), "目标工序", 100);
		String stableNode = codec.code(row.getRouteNodeCode(), "目标稳定节点", 100);
		String site = codec.code(row.getWorksiteCode(), "目标实际开工工位", 100);
		require(row.getProcessRouteId() != null
						&& row.getProcessRouteId().toString().equals(content.path("processRouteId").textValue())
						&& Objects.equals(row.getProcessRouteCode(), content.path("processRouteCode").textValue())
						&& row.getProcessRouteSnapshot() != null
						&& row.getProcessRouteSnapshot().equals(dependencies.path("route").path("procedureSnapshot").textValue()),
				"目标工单实际路线与冻结转换工程原文不一致");
		int matchedNodes = 0;
		for (var node : dependencies.path("workings")) {
			if (stableNode.equals(node.path("routeNodeCode").textValue()) && process.equals(node.path("processCode").textValue())) {
				matchedNodes++;
			}
		}
		require(matchedNodes == 1, "冻结转换工程未覆盖目标实际唯一稳定节点");
		var snapshot = new TreeMap<String, Object>();
		snapshot.put("arrangeId", row.getArrangeId().toString());
		snapshot.put("arrangeCode", row.getArrangeCode());
		snapshot.put("taskId", row.getTaskId().toString());
		snapshot.put("taskCode", row.getTaskCode());
		snapshot.put("produceTaskId", row.getProduceTaskId().toString());
		snapshot.put("produceTaskCode", row.getProduceTaskCode());
		snapshot.put("materialCode", row.getMaterialCode());
		snapshot.put("processRouteId", row.getProcessRouteId().toString());
		snapshot.put("processRouteCode", row.getProcessRouteCode());
		snapshot.put("processCode", process);
		snapshot.put("processName", row.getProcessName());
		snapshot.put("routeNodeCode", stableNode);
		snapshot.put("worksiteCode", site);
		snapshot.put("executionPolicySnapshot", row.getExecutionPolicySnapshot());
		snapshot.put("policyConfiguration", configuration);
		snapshot.put("standard", codec.objectDocument(row.getExecutionPolicySnapshot(), MAX_CONTRACT).get("physicalTransformStandard"));
		return new TargetProof(policy, snapshot, standard.getStandardId(), standard.getContentFingerprint());
	}

	/**
	 * 新来源完全独立的原文和 SHA，复用现有外层集合。算法仅适配实物和当前正量，源报工留空。
	 */
	private MesPhysicalTransformSourceBundleDTO bundle(Identity caller, String stockId, ReleaseEvidence release, TargetProof target) {
		var origin = release.origin();
		var rawSource = new TreeMap<String, Object>();
		rawSource.put("version", SOURCE_VERSION);
		rawSource.put("tenantId", caller.tenant().toString());
		rawSource.put("factoryCode", caller.factory());
		rawSource.put("actorUserId", caller.actor().toString());
		rawSource.put("actorCode", caller.account());
		rawSource.put("releaseOrigin", origin);
		rawSource.put("releaseShares", release.shares());
		rawSource.put("target", target.snapshot());
		String sourceSnapshot = boundedSnapshot(rawSource);
		String fingerprint = codec.fingerprint(SOURCE_VERSION, sourceSnapshot);
		var fact = new MesPhysicalTransformDTO.SourceFact();
		fact.setStockId(stockId);
		fact.setIdentifier(origin.path("identifier").textValue());
		fact.setMaterialCode(origin.path("materialCode").textValue());
		fact.setUnit(origin.path("unit").textValue());
		fact.setQuantity(codec.amount(release.available()));
		fact.setPhysicalObjectType(origin.path("objectType").textValue());
		fact.setPeerStockIds(List.of(stockId));
		fact.setFactSnapshot(sourceSnapshot);
		fact.setFingerprint(fingerprint);
		fact.setSourceChecksPassed(true);
		fact.setBlockingReasons(List.of());
		var entry = new MesPhysicalTransformSourceBundleDTO.Entry();
		entry.setStockId(stockId);
		entry.setSourceVersion(SOURCE_VERSION);
		entry.setSource(fact);
		entry.setSourceSnapshot(sourceSnapshot);
		entry.setSourceFingerprint(fingerprint);
		entry.setPolicyConfiguration(target.snapshot().get("policyConfiguration").toString());
		entry.setStandardId(target.standardId());
		entry.setStandardFingerprint(target.standardFingerprint());
		entry.setSourceChecksPassed(true);
		entry.setBlockingReasons(List.of());

		var bundle = new MesPhysicalTransformSourceBundleDTO();
		bundle.setVersion(MesPhysicalTransformSourceFreezeService.BUNDLE_VERSION);
		bundle.setTenantId(caller.tenant().toString());
		bundle.setFactoryCode(caller.factory());
		bundle.setActorUserId(caller.actor().toString());
		bundle.setActorCode(caller.account());
		bundle.setQuantityColumns(quantityColumns());
		bundle.setSources(List.of(entry));
		bundle.setExecutionAvailable(false);
		bundle.setMessage("已核来源及目标原工程，请按当前冻结内容登记转换原号");
		var bundleRaw = new TreeMap<String, Object>();
		bundleRaw.put("version", bundle.getVersion());
		bundleRaw.put("tenantId", bundle.getTenantId());
		bundleRaw.put("factoryCode", bundle.getFactoryCode());
		bundleRaw.put("actorUserId", bundle.getActorUserId());
		bundleRaw.put("actorCode", bundle.getActorCode());
		bundleRaw.put("quantityColumns", bundle.getQuantityColumns());
		bundleRaw.put("sources", bundle.getSources());
		bundle.setBundleSnapshot(boundedSnapshot(bundleRaw));
		bundle.setBundleFingerprint(codec.fingerprint(bundle.getVersion(), bundle.getBundleSnapshot()));
		return bundle;
	}

	/**
	 * 保存本次库表数量容量，过账沿真实目标列核精确量，禁止未经核定的四舍五入。
	 */
	private List<Map<String, String>> quantityColumns() {
		var rows = sourceLocks.quantityColumns();
		require(rows != null && rows.size() == 4, "需核对实际库存及三个流水量字段容量");
		var result = new ArrayList<Map<String, String>>();
		for (var row : rows) {
			var normalized = new LinkedHashMap<String, String>();
			for (String key : List.of("table_name", "column_name", "data_type", "numeric_precision", "numeric_scale")) {
				normalized.put(key, row.get(key));
			}
			require("numeric".equals(normalized.get("data_type")), "实际库存量和流水量须使用精确数值");
			result.add(normalized);
		}
		return List.copyOf(result);
	}

	private String boundedSnapshot(Object body) {
		String raw = codec.snapshot(body);
		codec.objectDocument(raw, MAX_SNAPSHOT);
		return raw;
	}

	private Identity identity(String access) {
		Long tenant = TenantContextHolder.getTenantId();
		var user = SecurityUtils.getUser();
		String factory = factoryAccess.require(access);
		require(tenant != null && tenant > 0 && user != null && user.getId() != null && user.getId() > 0,
				"放行实物核对须有实际租户、工厂和实名操作人");
		return new Identity(tenant, codec.code(factory, "实际工厂", 100), user.getId(),
				codec.code(user.getUsername(), "实际账号", 100));
	}

	private record Identity(Long tenant, String factory, Long actor, String account) {
	}

	private record ReleaseEvidence(ObjectNode origin, JsonNode shares, BigDecimal available) {
	}

	private record TargetProof(MesPhysicalTransformDTO.Policy policy, Map<String, Object> snapshot, String standardId,
							   String standardFingerprint) {
	}
}
