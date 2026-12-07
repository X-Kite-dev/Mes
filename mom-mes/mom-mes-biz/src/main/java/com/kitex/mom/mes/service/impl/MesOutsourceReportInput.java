package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.dto.MesOutsourceReportSourceDTO.Board;
import com.kitex.mom.mes.dto.MesOutsourceReportSourceDTO.Source;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.entity.MesTaskReportUnqualifiedEntity;
import com.kitex.mom.mes.enums.ReportModeEnum;
import com.kitex.mom.mes.mapper.MesOutsourceReportInputStore;
import com.kitex.mom.mes.mapper.MesTaskArrangeMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/** 以实际转序原件核对外协直接前序的开工、报工用量和原路恢复。其他前序仍走原执行门。 */
@Component
@RequiredArgsConstructor
public class MesOutsourceReportInput {

	private static final int MAX_SOURCES = 32;
	private static final int MAX_SOURCE_TEXT = 4096;
	private static final Pattern ID = Pattern.compile("[1-9][0-9]{0,18}");
	private static final Pattern QUANTITY = Pattern.compile("(?:0|[1-9][0-9]{0,13})(?:\\.[0-9]{1,6})?");
	private static final String NO_IDENTITY = "当前派工各道委外前序尚无可供同一规范单件或流转卡报工的实际到件";
	private static final String NOT_INSTALLED = "委外报工来源尚未启用，请核对累计升级 V4 第 521 节";
	private static final String IDENTITY_NOT_INSTALLED = "委外单件或流转卡来源尚未启用，请核对累计升级 V4 第 522 节";
	private static final ObjectMapper JSON = new ObjectMapper()
			.enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
			.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

	private final MesActualFactoryAccessService access;
	private final MesTaskArrangeMapper arrangements;
	private final MesExecutionNodeReader executionNodes;
	private final MesOutsourceReportInputStore store;
	private final MesPredecessorReportQuantity predecessorQuantity;

	/**
	 * 列出同一个实际接收派工上可用的原件。候选是查询时刻的库存，报工提交必须重读。
	 * @param arrangeCode 现场当前派工号，按实际租户工厂读取
	 * @return 委外来源是否必选及相应库存、批次、基本单位
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Board board(String arrangeCode) {
		String factory = access.require("read");
		require(arrangeCode != null && !arrangeCode.isBlank() && arrangeCode.length() <= 100, "请选择实际接收派工");
		var rows = arrangements.selectList(Wrappers.<MesTaskArrangeEntity>lambdaQuery()
				.eq(MesTaskArrangeEntity::getTenantId, TenantContextHolder.getTenantId())
				.eq(MesTaskArrangeEntity::getFactoryCode, factory)
				.eq(MesTaskArrangeEntity::getCode, arrangeCode).last("LIMIT 2"));
		require(rows.size() == 1, "当前工厂未找到唯一接收派工");
		var arrange = rows.get(0);
		var predecessors = executionNodes.read(arrange).predecessors();
		var outsourced = outsourcedCodes(predecessors);
		if (outsourced.isEmpty()) {
			return new Board(false, true, null, List.of());
		}
		var mode = mode(arrange);
		if (!ready(mode)) {
			return new Board(true, false, installationReason(mode), List.of());
		}
		var sources = candidates(arrange, outsourced);
		boolean complete = sources.stream().map(Source::predecessorCode).collect(Collectors.toSet()).containsAll(outsourced);
		String reason = complete ? null : "还有委外前序缺少该派工实际工位的可用到件";
		if (complete && !quantityMode(mode) && availableQuantity(sources, outsourced, mode, null).signum() <= 0) {
			reason = NO_IDENTITY;
		}
		return new Board(true, true, reason, sources);
	}

	/**
	 * 开工需要每条委外直接前序有实物到件。已有实际耗用的同一派工可复工收尾，新增报工仍核剩余件。
	 * @param arrange 当前已锁定的实际派工和工位
	 * @param predecessors 原工单真实直接前序
	 * @param resuming 是否为原加工段之后的复工
	 * @return 已由实际到件确认的外协工序任务号
	 */
	Set<String> requireStart(MesTaskArrangeEntity arrange, List<MesProduceTaskEntity> predecessors, boolean resuming) {
		var outsourced = outsourcedCodes(predecessors);
		if (outsourced.isEmpty()) {
			return outsourced;
		}
		var mode = mode(arrange);
		assertEnabled(mode);
		var sources = candidates(arrange, outsourced);
		Set<String> present = sources.stream().map(Source::predecessorCode)
				.collect(Collectors.toCollection(HashSet::new));
		if (resuming && !present.containsAll(outsourced)) {
			present.addAll(store.consumedPredecessors(arrange));
		}
		var missing = outsourced.stream().filter(code -> !present.contains(code)).sorted().toList();
		require(missing.isEmpty(), "以下委外前序尚未向当前派工实际工位签收入库：" + String.join("、", missing));
		if (!resuming && !quantityMode(mode)) {
			require(availableQuantity(sources, outsourced, mode, null).signum() > 0, NO_IDENTITY);
		}
		return outsourced;
	}

	/**
	 * 前序查询在委外份额中取各直接前序可用量的最小值，库存已经扣除实际耗用，不再重复扣本次报工累计。
	 * @return 普通派工为空；委外派工未到件或当前模式不可执行时为零
	 */
	BigDecimal available(MesTaskArrangeEntity arrange, ReportModeEnum mode, List<MesProduceTaskEntity> predecessors,
			String canonical) {
		var outsourced = outsourcedCodes(predecessors);
		if (outsourced.isEmpty()) {
			return null;
		}
		if (!ready(mode)) {
			return BigDecimal.ZERO;
		}
		return availableQuantity(candidates(arrange, outsourced), outsourced, mode, canonical);
	}

	/** 单件和卡只在同一真实身份的各条前序间取可用量，避免不同实物在汇合点相互借量。 */
	private BigDecimal availableQuantity(List<Source> sources, Set<String> outsourced, ReportModeEnum mode, String canonical) {
		if (quantityMode(mode)) {
			return minimumByPredecessor(sources, outsourced);
		}
		Map<String, List<Source>> byIdentity = new HashMap<>();
		for (var source : sources) {
			String identity = identity(source, mode);
			if (identity != null && (canonical == null || canonical.equals(identity))) {
				byIdentity.computeIfAbsent(identity, ignored -> new ArrayList<>()).add(source);
			}
		}
		return byIdentity.values().stream().map(rows -> minimumByPredecessor(rows, outsourced))
				.reduce(BigDecimal.ZERO, BigDecimal::add);
	}

	private BigDecimal minimumByPredecessor(List<Source> sources, Set<String> outsourced) {
		Map<String, BigDecimal> sums = new HashMap<>();
		sources.forEach(source -> sums.merge(source.predecessorCode(), new BigDecimal(source.availableQuantity()), BigDecimal::add));
		return outsourced.stream().map(code -> sums.getOrDefault(code, BigDecimal.ZERO))
				.min(BigDecimal::compareTo).orElse(BigDecimal.ZERO);
	}

	/** 同时保留实收库存余额和普通前序放行限制，供派工详情、工站和 PDA 使用同一可报量。 */
	BigDecimal combinedAvailable(MesTaskArrangeEntity arrange, ReportModeEnum mode, MesProduceTaskEntity current,
			List<MesProduceTaskEntity> predecessors) {
		return combinedAvailable(mode, current, predecessors, available(arrange, mode, predecessors, null));
	}

	/** 已按规范码读取实物额度的扫码入口复用当前额度，普通前序的原放行条件仍需满足。 */
	BigDecimal combinedAvailable(ReportModeEnum mode, MesProduceTaskEntity current,
			List<MesProduceTaskEntity> predecessors, BigDecimal physical) {
		var ordinary = physical == null ? predecessors : ordinaryPredecessors(predecessors);
		BigDecimal normal = predecessorQuantity.available(mode, current, ordinary);
		if (physical == null) {
			return normal;
		}
		return normal == null ? physical : normal.min(physical);
	}

	/** 保留普通前序的原数量及过站校验，明确只替代实际委外直接前序。 */
	List<MesProduceTaskEntity> ordinaryPredecessors(List<MesProduceTaskEntity> predecessors) {
		return predecessors.stream().filter(row -> !isOutsource(row)).toList();
	}

	/** 源库存状态会随转序和实耗变化，冻结派工的离线许可无法锁定本次原件。 */
	boolean requiresSources(MesTaskArrangeEntity arrange) {
		if (arrange.getPredecessorNodeCodes() == null || arrange.getPredecessorNodeCodes().isBlank()) {
			return false;
		}
		return requiresSources(executionNodes.read(arrange).predecessors());
	}

	/** 扫码查询已读完整冻结图时复用本次实际前序判断。 */
	boolean requiresSources(List<MesProduceTaskEntity> predecessors) {
		return predecessors.stream().anyMatch(MesOutsourceReportInput::isOutsource);
	}

	/** 在当前已授权租户工厂内按原实物码或出库单号查对应接收派工。 */
	Set<Long> scannedArrangements(long tenant, String factory, String identifier) {
		if (identifier.length() > 200 || !store.installed()) {
			return Set.of();
		}
		return Set.copyOf(store.receivedArrangementIds(tenant, factory, identifier));
	}

	/**
	 * 在实际工单事务锁下校验每一份显式选择。汇合节点按每条原委外前序分别守恒，多个批次不能相互补齐。
	 * @param arrange 已锁定、核对实际工位的接收派工
	 * @param mode 当前有效冻结报工方式
	 * @param predecessors 当前实际工序的所有直接前序
	 * @param requested 原报工实际良品或不良数量
	 * @param canonical 已通过正常执行入口解析的规范单件或卡码
	 * @param sourcesJson 完整选择原文，与本次报工原请求同时持久化
	 * @param approvedReturn 是否已走独立批准退回轮次
	 * @return 按实际原件确认的扣减计划，普通报工为空
	 */
	Plan prepare(MesTaskArrangeEntity arrange, ReportModeEnum mode, List<MesProduceTaskEntity> predecessors,
			BigDecimal requested, String canonical, String sourcesJson, boolean approvedReturn) {
		var outsourced = outsourcedCodes(predecessors);
		if (outsourced.isEmpty() || approvedReturn) {
			require(sourcesJson == null, "当前报工无需重新选择委外到件，请使用本次原工序或原批准退回记录");
			return null;
		}
		assertEnabled(mode);
		require(sourcesJson != null, "请选择当前派工的实际委外到件和本次耗用数量");
		require(requested != null && requested.signum() > 0, "委外原件报工数量须大于零");
		if (!quantityMode(mode)) {
			require(canonical != null && !canonical.isBlank(), "缺少已解析的规范单件或流转卡码");
		}
		boolean serial = mode == ReportModeEnum.ONE_CODE || mode == ReportModeEnum.PACKAGE_ONE_CODE;
		if (serial) {
			require(requested.compareTo(BigDecimal.ONE) == 0, "委外单件原件每次只允许按一件报工");
		}
		var picks = parse(sourcesJson);
		var sources = candidates(arrange, outsourced);
		var byTransfer = sources.stream()
				.collect(Collectors.toMap(Source::transferId, Function.identity()));
		Map<String, BigDecimal> sums = new HashMap<>();
		Set<String> units = new HashSet<>();
		for (var pick : picks) {
			var source = byTransfer.get(pick.transferId());
			require(source != null && Objects.equals(arrange.getMatCode(), source.materialCode()),
					"所选原件已退回、用完、过期，或与当前派工工位不一致，请重新核对到件");
			if (!quantityMode(mode)) {
				require(canonical.equals(identity(source, mode)), "所选实际到件与本次报工的规范单件或流转卡不一致");
			}
			if (serial) {
				require(pick.quantity().compareTo(BigDecimal.ONE) == 0, "每道委外前序须选一份完整单件原件");
			}
			require(pick.quantity().compareTo(new BigDecimal(source.availableQuantity())) <= 0,
					"委外原件 " + pick.transferId() + " 可用量已变化，请刷新原库存");
			units.add(source.unit());
			sums.merge(source.predecessorCode(), pick.quantity(), BigDecimal::add);
		}
		require(units.size() == 1 && sums.keySet().equals(outsourced)
					&& sums.values().stream().allMatch(amount -> amount.compareTo(requested) == 0),
				"每条实际委外前序所选原件的基本单位须一致，且该前序总耗用量须等于本次报工量");
		return new Plan(Set.copyOf(outsourced), units.iterator().next(), sourcesJson,
				picks.stream().map(Pick::transferId).toList(),
				mode == ReportModeEnum.TRANSFER_CARD ? availableQuantity(sources, outsourced, mode, canonical) : null);
	}

	/** 在原生报工必要写内过账。正常报工及批准路线退回没有新增原件扣减。 */
	@Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
	public void consume(Plan plan, MesTaskArrangeEntity arrange, long reportId, String kind) {
		if (plan != null) {
			var actor = SecurityUtils.getUser();
			require(actor != null, "委外原件报工需要实际人员或现有入口的认证执行身份");
			store.consume(arrange, reportId, kind, plan.selectionJson(), plan.transferIds(), actor.getId(), actor.getUsername());
		}
	}

	/** 已经登记的不良仅校验原选择全文，失败原号不读取或扣减现行库存。 */
	void verifyNgReplay(MesTaskReportUnqualifiedEntity report, String sourcesJson) {
		var original = store.installed()
				? store.originalSelections(report.getTenantId(), report.getFactoryCode(), report.getId(), "NG") : List.<String>of();
		var actual = sourcesJson == null ? List.of() : List.of(sourcesJson);
		require(original.equals(actual), "原不良请求已绑定不同的委外到件选择，请核对原记录");
	}

	/** 用于阻止普通部分纠正不经选择拆分原委外份额。 */
	boolean hasGoodUse(MesTaskReportEntity report) {
		return store.installed() && !store.originalTransfers(report.getTenantId(), report.getFactoryCode(), report.getId()).isEmpty();
	}

	/** 合格品原审批完成实物撤销后，同事务恢复原报工占用的每一笔原库存份额。 */
	@Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
	public void restoreGood(MesTaskReportEntity report, String childReverseRequestId) {
		if (!store.installed()) {
			return;
		}
		var originals = store.originalTransfers(report.getTenantId(), report.getFactoryCode(), report.getId());
		if (originals.isEmpty()) {
			return;
		}
		require(store.ready(), NOT_INSTALLED);
		var authority = MesReportReverseExecutionAuthority.requireCurrent();
		var scope = authority.scopes.get(report.getId());
		require(scope != null && Objects.equals(scope.getChildReverseRequestId(), childReverseRequestId),
				"原委外耗用未包含在本次异岗批准的原报工冲销范围内");
		store.restore(report.getTenantId(), report.getFactoryCode(), report.getId(), authority.requestId,
				childReverseRequestId, originals, authority.reviewerId, authority.reviewerCode);
	}

	/** 在原请求捕获和实际校验处共用同一个严格输入协议。 */
	static List<Pick> parse(String raw) {
		require(raw != null && raw.length() <= MAX_SOURCE_TEXT, "委外到件选择缺失或原文超长");
		JsonNode root;
		try {
			root = JSON.readTree(raw);
		}
		catch (JsonProcessingException failure) {
			throw new CheckedException("委外到件选择原文损坏，请重新选择", failure);
		}
		require(root != null && root.isArray() && root.size() >= 1 && root.size() <= MAX_SOURCES,
				"每次报工请选择 1 至 " + MAX_SOURCES + " 份实际委外到件");
		Set<String> identifiers = new HashSet<>();
		List<Pick> result = new ArrayList<>();
		for (var node : root) {
			String transferId = node.path("transferId").textValue();
			String quantity = node.path("quantity").textValue();
			require(node.isObject() && node.size() == 2 && transferId != null && ID.matcher(transferId).matches()
						&& quantity != null && QUANTITY.matcher(quantity).matches(), "原转序主键和耗用数量须使用完整精确文本");
			try {
				Long.parseLong(transferId);
			}
			catch (NumberFormatException failure) {
				throw new CheckedException("委外原转序主键超出有效范围", failure);
			}
			BigDecimal amount = new BigDecimal(quantity);
			require(identifiers.add(transferId) && amount.signum() > 0, "每份实际到件只能选择一次且本次耗用量必须为正");
			result.add(new Pick(transferId, amount));
		}
		return List.copyOf(result);
	}

	private List<Source> candidates(MesTaskArrangeEntity arrange, Set<String> required) {
		if (arrange.getActualWorksiteCode() == null || arrange.getActualWorksiteCode().isBlank()) {
			return List.of();
		}
		return store.sources(arrange, !quantityMode(mode(arrange))).stream()
				.filter(source -> required.contains(source.predecessorCode())).toList();
	}

	private void assertEnabled(ReportModeEnum mode) {
		require(ready(mode), installationReason(mode));
	}

	private boolean ready(ReportModeEnum mode) {
		return quantityMode(mode) ? store.ready() : store.identityReady();
	}

	private String installationReason(ReportModeEnum mode) {
		return quantityMode(mode) ? NOT_INSTALLED : IDENTITY_NOT_INSTALLED;
	}

	private String identity(Source source, ReportModeEnum mode) {
		return mode == ReportModeEnum.TRANSFER_CARD ? source.travelerCode() : source.serialNumber();
	}

	private static ReportModeEnum mode(MesTaskArrangeEntity arrange) {
		return ReportModeEnum.fromCodes(arrange.getReportMode(), arrange.getRouteType());
	}

	static boolean quantityMode(ReportModeEnum mode) {
		return mode == ReportModeEnum.QUANTITY || mode == ReportModeEnum.PACKAGE_QUANTITY;
	}

	private static Set<String> outsourcedCodes(List<MesProduceTaskEntity> predecessors) {
		return predecessors.stream().filter(MesOutsourceReportInput::isOutsource).map(MesProduceTaskEntity::getCode)
				.collect(Collectors.toUnmodifiableSet());
	}

	private static boolean isOutsource(MesProduceTaskEntity node) {
		String snapshot = node.getApsOperationSnapshot();
		if (snapshot == null || snapshot.isBlank()) {
			return false;
		}
		try {
			var value = JSON.readTree(snapshot);
			require(value != null && value.isObject(), "原工序的冻结 APS 资源快照不是有效对象");
			return "OUTSOURCE".equals(value.path("resourceType").asText());
		}
		catch (JsonProcessingException failure) {
			throw new CheckedException("无法读取实际前序工序的冻结 APS 快照", failure);
		}
	}

	/** 一份已选实际转序主键及其基本单位数量。 */
	record Pick(String transferId, BigDecimal quantity) {
	}

	/** 原前序、基本单位、原请求及该规范流转卡在委外前序的扣减前额度。 */
	record Plan(Set<String> predecessorCodes, String unit, String selectionJson, List<String> transferIds,
			BigDecimal travelerAvailable) {
	}
}
