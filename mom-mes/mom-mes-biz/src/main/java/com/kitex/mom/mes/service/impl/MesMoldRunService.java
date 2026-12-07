package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.component.PermissionService;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.dto.MesMoldCycleDTO.Evidence;
import com.kitex.mom.mes.dto.MesMoldRunDTO.Basis;
import com.kitex.mom.mes.dto.MesMoldRunDTO.Defect;
import com.kitex.mom.mes.dto.MesMoldRunDTO.Entry;
import com.kitex.mom.mes.dto.MesMoldRunDTO.Preparation;
import com.kitex.mom.mes.dto.MesMoldRunDTO.Receipt;
import com.kitex.mom.mes.dto.MesMoldRunDTO.Report;
import com.kitex.mom.mes.dto.MesMoldRunDTO.Resolution;
import com.kitex.mom.mes.dto.MesMoldRunDTO.Submit;
import com.kitex.mom.mes.dto.MesMoldRunDTO.View;
import com.kitex.mom.mes.dto.MesTaskReportUnqualifiedVO;
import com.kitex.mom.mes.dto.MesTaskReportVO;
import com.kitex.mom.mes.entity.MesTaskReportUnqualifiedEntity;
import com.kitex.mom.mes.enums.MesReportChannelEnum;
import com.kitex.mom.mes.mapper.MesMoldRunMapper;
import com.kitex.mom.mes.service.MesReportCommandService;
import com.kitex.mom.mes.service.MesTaskReportService;
import com.kitex.mom.mes.service.MesTaskReportUnqualifiedService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/** 将现场模次和逐穴计数接入原生产报工，保存同一事务的原始观察及正式报工凭证。 */
@Service
@RequiredArgsConstructor
public class MesMoldRunService {

	private static final String NG_PERMISSION = "mesTaskReport:unqualified";
	private static final Set<String> NG_MODES = Set.of("NONE", "FEED", "POLICY");

	private final MesActualFactoryAccessService factoryAccess;
	private final MesMoldRunMapper runs;
	private final MesMoldRunPreparation preparation;
	private final MesMoldCycleService cycles;
	private final MesReportCommandService reportCommands;
	private final MesTaskReportService reports;
	private final MesTaskReportUnqualifiedService ngReports;
	private final PermissionService permissions;
	private final MesPhysicalTransformCodec codec;
	private final ObjectMapper json;

	/** 本派工的入口核对无需取得实际报工单位、不良项目或逐笔历史回执。 */
	@Transactional(readOnly = true)
	public Entry entry(String arrangeId, MesReportChannelEnum channel) {
		String factory = factoryAccess.require("read");
		checkChannel(channel);
		long arrange = codec.id(arrangeId);
		if (!runs.installed()) {
			return new Entry(false, false);
		}
		long tenant = TenantContextHolder.getTenantId();
		boolean history = runs.hasHistory(tenant, factory, arrange);
		String permission = channel == MesReportChannelEnum.MOBILE ? "mesStationPass:report" : "mesTaskReport:report";
		if (!permissions.hasPermission(permission) || !preparation.entryAvailable(tenant, factory, arrange, channel)) {
			return new Entry(false, history);
		}
		try {
			return new Entry(factory.equals(factoryAccess.require("write")), history);
		}
		catch (CheckedException unavailable) {
			return new Entry(false, history);
		}
	}

	/**
	 * 读取当前作业员可报工的在机模具和原工程，返回提交时必须重核的摘要。
	 * @param arrangeId 已开工的实际派工 ID 文本
	 * @param channel 实际人工终端，用于核对冻结渠道权限
	 * @return 当前实际模具、穴位及不良报工权限
	 */
	@Transactional(readOnly = true)
	public Preparation prepare(String arrangeId, MesReportChannelEnum channel) {
		String factory = factoryAccess.require("read");
		checkInstalled();
		checkChannel(channel);
		long tenant = TenantContextHolder.getTenantId();
		Basis basis = preparation.preview(tenant, factory, codec.id(arrangeId), channel);
		boolean canReportNg = permissions.hasPermission(NG_PERMISSION);
		return new Preparation(basis, basisFingerprint(basis), canReportNg,
				canReportNg ? runs.defects(tenant, factory) : List.of());
	}

	/** 按原派工回读最新 20 段，保留实际良品账状态和首笔逐穴计数。 */
	@Transactional(readOnly = true)
	public List<View> recent(String arrangeId) {
		String factory = factoryAccess.require("read");
		checkInstalled();
		return runs.recent(TenantContextHolder.getTenantId(), factory, codec.id(arrangeId)).stream()
				.map(this::readView).toList();
	}

	/** 按原请求号回读本厂原记录，传回空值表示读取当下尚无已提交结果。 */
	@Transactional(readOnly = true)
	public View receipt(String requestId) {
		String factory = factoryAccess.require("read");
		checkInstalled();
		return readView(runs.receipt(TenantContextHolder.getTenantId(), factory, requestId(requestId)));
	}

	/** 按工厂实际生产段编号追查原单，历史记录无需依赖当前工程状态。 */
	@Transactional(readOnly = true)
	public View receiptByRun(String arrangeId, String runCode) {
		String factory = factoryAccess.require("read");
		checkInstalled();
		return readView(runs.receiptByRun(TenantContextHolder.getTenantId(), factory, codec.id(arrangeId),
				codec.code(runCode, "生产段编号", 100)));
	}

	/** 操作员按真实生产段确认在原设备窗口内采得的增量。已换模、复工或选错派工时拒绝代用。 */
	@Transactional(readOnly = true)
	public Evidence deviceCycles(String arrangeId, String runCode, MesReportChannelEnum channel) {
		String factory = factoryAccess.require("read");
		checkInstalled();
		checkChannel(channel);
		var basis = preparation.preview(TenantContextHolder.getTenantId(), factory, codec.id(arrangeId), channel);
		return cycles.forBasis(basis, runCode);
	}

	/**
	 * 逐穴计数、按品项划分的原不良单及原良品单一次提交。原号重提先读已提交记录，
	 * 内容或入口有变化时拒绝覆盖。任一必要写入失败由原事务整体回滚。
	 * @param arrangeId 真实派工 ID 文本
	 * @param command 首次保存的生产段观察及确认的冻结布局摘要
	 * @param channel 由控制器指定的当前人工入口
	 * @return 原生产段完整回执和现行良品账状态
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
	public View submit(String arrangeId, Submit command, MesReportChannelEnum channel) {
		String factory = factoryAccess.require("write");
		checkInstalled();
		checkChannel(channel);
		long tenant = TenantContextHolder.getTenantId();
		long arrange = codec.id(arrangeId);
		var user = SecurityUtils.getUser();
		var totals = count(command);
		String channelCode = channel.name();
		String fingerprint = commandFingerprint(tenant, factory, arrange, user.getId(), channelCode, command);
		String request = command.requestId();
		JsonNode first = lockedOriginal(tenant, factory, request, fingerprint, channelCode);
		if (first != null) {
			require(!first.path("cancelled").asBoolean(), "原号已永久撤回，请按实际生产段重新核对");
			return requiredView(tenant, factory, request);
		}
		if (!totals.ng().isEmpty()) {
			require(permissions.hasPermission(NG_PERMISSION), "当前作业员没有不良上报权限");
			var enabledDefects = runs.defects(tenant, factory).stream().map(Defect::code).collect(Collectors.toSet());
			require(enabledDefects.containsAll(totals.ng().keySet()), "不良品项已停用或不归属本工厂，请刷新后核对原观察");
		}
		cycles.lockRun(tenant, factory, command.runCode());
		require(runs.runRequest(tenant, factory, command.runCode()) == null, "此生产段已有原记录，请按生产段编号查询");

		// 与普通良品报工的锁序一致。随后固定原工单、派工和当前在机行，避免超额、串单或换模。
		String goodRequest = nativeRequest("G", tenant, request, "");
		if (totals.good() > 0) {
			reportCommands.lockRequests(List.of(goodRequest));
		}
		Basis basis = preparation.forSubmit(tenant, factory, arrange, channel, totals.good() > 0,
				command.manualOverrideReason());
		require(basisFingerprint(basis).equals(command.expectedFingerprint()), "工位、装模或原工程已变化，请刷新后重新核对生产段");
		checkEnabledCavities(basis, totals);
		var evidence = cycles.forSubmit(basis, command.runCode(), command.cycleCaptureId(), command.cycles());

		// 良品提交可能完成原派工。先登记不良，任何后续失败仍回滚本次全部原单。
		List<Report> ng = postNg(command, basis, totals.ng());
		Report good = totals.good() == 0 ? null : postGood(command, basis, goodRequest, totals.good(), channel);
		Receipt receipt = new Receipt(request, command.runCode(), user.getId().toString(), user.getUsername(),
				LocalDateTime.now().toString(), basis, command, totals.good(), totals.ngQuantity(), totals.empty(), good, ng,
				evidence);
		Long goodId = good == null ? null : Long.valueOf(good.reportId());
		require(runs.insert(IdWorker.getId(), tenant, factory, arrange, request, command.runCode(), user.getId(),
				channelCode, fingerprint, goodId, codec.snapshot(receipt)) == 1, "生产段原记录未保存，整段报工回滚");
		return requiredView(tenant, factory, request);
	}

	/**
	 * 在提交同一原号的锁内判定结果。已记账返回原记录，未记账永久封存原号，随后迟到命令不能入账。
	 * @param arrangeId 原派工 ID 文本
	 * @param command 本机首次落盘的完整原命令
	 * @param channel 原终端入口
	 * @return 已入账或已撤回的确定结果
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
	public Resolution cancel(String arrangeId, Submit command, MesReportChannelEnum channel) {
		String factory = factoryAccess.require("write");
		checkInstalled();
		checkChannel(channel);
		require(command != null, "须提供待确认的原报工命令");
		String request = requestId(command.requestId());
		long tenant = TenantContextHolder.getTenantId();
		long arrange = codec.id(arrangeId);
		long actor = SecurityUtils.getUser().getId();
		String channelCode = channel.name();
		String fingerprint = commandFingerprint(tenant, factory, arrange, actor, channelCode, command);
		JsonNode first = lockedOriginal(tenant, factory, request, fingerprint, channelCode);
		if (first != null) {
			return first.path("cancelled").asBoolean()
					? new Resolution(true, null) : new Resolution(false, requiredView(tenant, factory, request));
		}
		require(runs.cancel(tenant, factory, arrange, request, actor, channelCode, fingerprint) == 1,
				"原号撤回未保存，请保留原请求并重试");
		return new Resolution(true, null);
	}

	/** 同一工厂原号锁和数据库守卫使用同一字面协议，在锁内判断入账或撤回。 */
	private JsonNode lockedOriginal(long tenant, String factory, String request, String fingerprint, String channel) {
		require(runs.lock("MES_MOLD_RUN_507:REQUEST:" + tenant + ":" + request), "此原请求正在办理，请稍后按原号查询");
		String original = runs.originalCommand(tenant, factory, request);
		if (original == null) {
			return null;
		}
		JsonNode first = codec.objectDocument(original, 4096);
		require(fingerprint.equals(first.path("fingerprint").asText()) && channel.equals(first.path("channel").asText()),
				"原号已用于不同生产段、计数、人员或入口，请核对首次回执");
		return first;
	}

	private String commandFingerprint(long tenant, String factory, long arrange, long actor, String channel,
			Submit command) {
		return codec.fingerprint("MES_MOLD_RUN_COMMAND_V1", codec.snapshot(List.of(tenant, factory, arrange, actor, channel, command)));
	}

	/** 核出入数量完整性，防止重复穴位、没有模次依据和同一件重复计入。 */
	private Totals count(Submit command) {
		require(command != null, "请填写实际模次和逐穴结果");
		requestId(command.requestId());
		codec.code(command.runCode(), "生产段编号", 100);
		require(command.expectedFingerprint() != null && command.expectedFingerprint().matches("[0-9a-f]{64}"),
				"缺少已核的在机工程摘要");
		require(command.cycles() != null && command.cycles() > 0, "实际模次须为正整数");
		require(command.ngAccountingMode() != null && NG_MODES.contains(command.ngAccountingMode()), "请选择实际不良耗料依据");
		if (command.manualOverrideReason() != null) {
			codec.code(command.manualOverrideReason(), "人工接管理由", 300);
		}
		var cavities = command.cavities();
		require(cavities != null && !cavities.isEmpty() && cavities.size() <= 64, "须采集全部启用穴位");
		Set<String> codes = new HashSet<>();
		Map<String, Long> ng = new TreeMap<>();
		long good = 0;
		long ngQuantity = 0;
		long empty = 0;
		for (var row : cavities) {
			require(row != null && row.code() != null && codes.add(row.code()), "穴位重复或缺少编码");
			require(nonnegative(row.good()) && nonnegative(row.ng()) && nonnegative(row.empty())
					&& row.good().longValue() + row.ng() + row.empty() == command.cycles(),
					"穴位 " + row.code() + " 的良品、不良和未出件合计须等于实际模次");
			if (row.ng() > 0) {
				String defect = codec.code(row.defectCode(), "不良品项", 100);
				ng.merge(defect, row.ng().longValue(), Long::sum);
			}
			else {
				require(row.defectCode() == null, "没有不良数量的穴位请清除不良品项");
			}
			good += row.good();
			ngQuantity += row.ng();
			empty += row.empty();
		}
		return new Totals(codes, good, ngQuantity, empty, ng);
	}

	/** 一段只填报工程中启用的穴；停用穴仍随整版依据长期保留。 */
	private void checkEnabledCavities(Basis basis, Totals totals) {
		Set<String> enabled = new HashSet<>();
		for (var cavity : basis.layout().getCavities()) {
			if (Boolean.TRUE.equals(cavity.getEnabled())) {
				require(enabled.add(cavity.getCode()), "原工程的启用穴位重复");
			}
		}
		require(!enabled.isEmpty() && enabled.equals(totals.codes()), "报工穴位与原工程启用穴位不符");
	}

	/** 同一品项的原不良单聚合一次，耗料和质量后续仍沿原生不良链路。 */
	private List<Report> postNg(Submit command, Basis basis, Map<String, Long> byDefect) {
		List<Report> result = new ArrayList<>();
		long tenant = Long.parseLong(basis.tenantId());
		for (var entry : byDefect.entrySet()) {
			String request = nativeRequest("N", tenant, command.requestId(), entry.getKey());
			var dto = new MesTaskReportUnqualifiedVO();
			dto.setRequestId(request);
			dto.setArrangeCode(basis.arrangeCode());
			dto.setUnPassNum(BigDecimal.valueOf(entry.getValue()));
			dto.setUnqualifiedType(entry.getKey());
			dto.setMaterialAccountingMode(command.ngAccountingMode());
			reports.unqualifiedInProductionTransaction(dto);
			var saved = ngReports.getOne(new LambdaQueryWrapper<MesTaskReportUnqualifiedEntity>()
					.eq(MesTaskReportUnqualifiedEntity::getTenantId, tenant)
					.eq(MesTaskReportUnqualifiedEntity::getFactoryCode, basis.factoryCode())
					.eq(MesTaskReportUnqualifiedEntity::getRequestId, request));
			require(saved != null && saved.getId() != null, "无法回读正式不良原单，整段报工回滚");
			result.add(new Report(saved.getId().toString(), request, entry.getValue(), entry.getKey()));
		}
		return List.copyOf(result);
	}

	/** 上报良品总数，沿既有人工入口执行设备门、工艺时限、报工和原产量入账。 */
	private Report postGood(Submit command, Basis basis, String request, long quantity, MesReportChannelEnum channel) {
		var dto = new MesTaskReportVO();
		dto.setRequestId(request);
		dto.setArrangeCode(basis.arrangeCode());
		dto.setDeviceCode(basis.deviceCode());
		dto.setWorksiteCode(basis.worksiteCode());
		dto.setPassNum(BigDecimal.valueOf(quantity));
		dto.setManualOverrideReason(command.manualOverrideReason());
		reports.reportInProductionTransaction(dto, channel);
		require(dto.getReportId() != null, "无法回读正式良品原单，整段报工回滚");
		return new Report(dto.getReportId().toString(), request, quantity, null);
	}

	/** 保留原始依据全文，以独立命名空间避免和原报工命令摘要混用。 */
	private String basisFingerprint(Basis basis) {
		return codec.fingerprint("MES_MOLD_RUN_BASIS_V1", codec.snapshot(basis));
	}

	/** 每个来源的正式原号固定于首次生产段请求，重试时不可生成另一份原报工。 */
	private String nativeRequest(String kind, long tenant, String request, String defect) {
		String body = codec.snapshot(List.of(tenant, request, defect));
		return "M507-" + kind + "-" + codec.fingerprint("MES_MOLD_RUN_REPORT_" + kind, body).substring(0, 48);
	}

	private void checkInstalled() {
		require(runs.installed(), "当前 MES 尚未启用模穴报工");
	}

	private void checkChannel(MesReportChannelEnum channel) {
		require(channel == MesReportChannelEnum.STATION || channel == MesReportChannelEnum.MOBILE, "须沿已授权的人工入口执行");
	}

	private String requestId(String value) {
		require(value != null && value.matches("[A-Za-z0-9_-]{16,64}"), "模具生产段原请求号无效");
		return value;
	}

	private boolean nonnegative(Integer quantity) {
		return quantity != null && quantity >= 0;
	}

	private View requiredView(long tenant, String factory, String request) {
		View result = readView(runs.receipt(tenant, factory, request));
		require(result != null, "模具生产段原记录不可核对");
		return result;
	}

	/** 历史读取保留原件完整性，任何反序列化错误均可定位为回执读取失败。 */
	private View readView(String source) {
		if (source == null) {
			return null;
		}
		try {
			View result = json.readValue(source, View.class);
			require(result != null && Objects.nonNull(result.original()), "缺少实际模具生产段原件");
			return result;
		}
		catch (JsonProcessingException failure) {
			throw new CheckedException("模具生产段原回执无法完整读取", failure);
		}
	}

	/** 组账用的已核穴位、良品、实际不良和未出件数。 */
	private record Totals(Set<String> codes, long good, long ngQuantity, long empty, Map<String, Long> ng) {
	}
}
