package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.component.PermissionService;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.dto.MesFurnaceBatchDTO.Action;
import com.kitex.mom.mes.dto.MesFurnaceBatchDTO.Batch;
import com.kitex.mom.mes.dto.MesFurnaceBatchDTO.Command;
import com.kitex.mom.mes.dto.MesFurnaceBatchDTO.Desk;
import com.kitex.mom.mes.dto.MesFurnaceBatchDTO.Dispatch;
import com.kitex.mom.mes.dto.MesFurnaceBatchDTO.Entry;
import com.kitex.mom.mes.dto.MesFurnaceBatchDTO.Member;
import com.kitex.mom.mes.dto.MesFurnaceBatchDTO.Parameter;
import com.kitex.mom.mes.dto.MesFurnaceBatchDTO.Profile;
import com.kitex.mom.mes.dto.MesFurnaceBatchDTO.ProfileEdit;
import com.kitex.mom.mes.dto.MesFurnaceBatchDTO.Reading;
import com.kitex.mom.mes.dto.MesFurnaceBatchDTO.Receipt;
import com.kitex.mom.mes.dto.MesTaskReportUnqualifiedVO;
import com.kitex.mom.mes.dto.MesTaskReportVO;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskReportUnqualifiedEntity;
import com.kitex.mom.mes.enums.MesReportChannelEnum;
import com.kitex.mom.mes.mapper.MesFurnaceBatchStore;
import com.kitex.mom.mes.mapper.MesFurnaceBatchStore.BatchRow;
import com.kitex.mom.mes.mapper.MesFurnaceBatchStore.CommandRow;
import com.kitex.mom.mes.mapper.MesFurnaceBatchStore.Load;
import com.kitex.mom.mes.mapper.MesFurnaceBatchStore.MemberRow;
import com.kitex.mom.mes.mapper.MesFurnaceBatchStore.Progress;
import com.kitex.mom.mes.mapper.MesFurnaceBatchStore.Scope;
import com.kitex.mom.mes.mapper.MesFurnaceBatchStore.Site;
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
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/** 现场炉批动作编排。物理装卸沿原成员记账，产量和计划通知沿原良品及不良报工提交。 */
@Service
@RequiredArgsConstructor
public class MesFurnaceBatchService {

	private static final String CONFIGURE = "mesExecutionTemplate:publish";
	private static final String NG = "mesTaskReport:unqualified";
	private static final Set<String> ACCOUNTING = Set.of("NONE", "FEED", "POLICY");
	private static final TypeReference<List<Parameter>> PARAMETERS = new TypeReference<>() {};
	private static final TypeReference<List<Reading>> READINGS = new TypeReference<>() {};
	private static final TypeReference<List<String>> SOURCE_IDS = new TypeReference<>() {};

	private final MesActualFactoryAccessService access;
	private final PermissionService permissions;
	private final MesFurnaceBatchStore store;
	private final MesFurnaceBasis basis;
	private final MesFurnaceProcess process;
	private final MesProductionTaskMutex productionMutex;
	private final MesMoldRunMapper defects;
	private final MesTaskReportService reports;
	private final MesTaskReportUnqualifiedService unqualified;
	private final MesReportCommandService reportCommands;
	private final MesPhysicalTransformCodec codec;
	private final ObjectMapper json;

	/**
	 * 从当前真实派工、已发布规则和确切的原炉批关系判断入口资格。
	 * 原工作台和实际炉批动作继续独立校验工厂授权、冻结策略及实物依据。
	 *
	 * @param anchorId 当前派工的主键文本
	 * @param channel 调用方要查询的工站或移动端报工权限
	 */
	@Transactional(readOnly = true)
	public Entry entry(String anchorId, MesReportChannelEnum channel) {
		requireChannel(channel);
		var org = scope("read");
		var anchor = basis.findDispatch(org, codec.id(anchorId));
		if (anchor == null || !store.installed()) {
			return new Entry(false, false, false);
		}
		boolean history = store.hasHistory(org, anchor.getId());
		boolean operator = assignedOperator(anchor, channel, SecurityUtils.getUser().getUsername());
		boolean configure = configurationPermission(channel);
		if (!operator && !configure) {
			return new Entry(false, history, false);
		}
		var site = basis.entrySite(org, anchor);
		if (site == null) {
			return new Entry(false, history, false);
		}
		var profile = operator ? read(store.profile(org, site), Profile.class) : null;
		boolean operate = operator && (enabled(profile) || store.hasOpenOriginal(org, site, anchor.getId()));
		boolean write = (operate || configure) && writeAuthorized(org);
		return new Entry(write && operate, history, write && configure);
	}

	/** 当前派工资源、在炉原单、原成员以及上线后的历史回查。 */
	@Transactional(readOnly = true)
	public Desk desk(String anchorId, MesReportChannelEnum channel) {
		var org = scope("read");
		requireChannel(channel);
		var anchor = basis.dispatch(org, codec.id(anchorId), false);
		var dispatch = basis.view(anchor, null);
		if (!store.installed()) {
			return new Desk(false, false, false, false, dispatch, null, null, List.of(), List.of(), List.of());
		}
		var history = store.recent(org, anchor.getId());
		var site = basis.entrySite(org, anchor);
		if (site == null) {
			return new Desk(true, false, false, false, dispatch, null, null, history, List.of(), List.of());
		}
		var profile = read(store.profile(org, site), Profile.class);
		String actor = SecurityUtils.getUser().getUsername();
		boolean operator = assignedOperator(anchor, channel, actor);
		boolean configure = configurationPermission(channel);
		// 已停用时沿本派工原炉批续办，只有启用工位可选择完全匹配的其它在炉批。
		boolean published = enabled(profile);
		var original = operator && !published ? store.openOriginal(org, site, anchor.getId()) : null;
		boolean operate = operator && (published || original != null);
		boolean write = (operate || configure) && writeAuthorized(org);
		var current = write && operate ? (published ? store.activeAtSite(org, site) : original) : null;
		boolean loading = current != null && "LOADING".equals(current.progress().status());
		boolean deviceBusy = current == null && store.deviceOccupied(org, site.device());
		return new Desk(true, write && operate, write && configure, deviceBusy, basis.view(anchor, site.route()), profile,
				current == null ? null : view(org, current), history,
				loading ? basis.candidates(org, anchor, site, actor) : List.of(),
				write && operate && permissions.hasPermission(NG) ? defects.defects(org.tenant(), org.factory()) : List.of());
	}

	/** 按本组织炉批 ID 读取原规则、实际加工与每行原报工。 */
	@Transactional(readOnly = true)
	public Batch batch(String batchId) {
		var org = scope("read");
		installed();
		return view(org, requireBatch(org, codec.id(batchId), false));
	}

	/** 未取得可信回包时按本人原号查结果。当前待锁或未入账均不会伪造回执。 */
	@Transactional(readOnly = true)
	public Receipt receipt(String requestId) {
		var org = scope("read");
		installed();
		var original = store.original(org, request(requestId));
		if (original == null || "PROFILE".equals(original.operation())) {
			return null;
		}
		require(original.actor() == SecurityUtils.getUser().getId(), "该原操作不属于当前办理人");
		return result(original, Receipt.class);
	}

	/** 审批发布岗位对真实节点和设备保存不可改写的新规则版本。 */
	@Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
	public Profile publishProfile(String anchorId, ProfileEdit edit) {
		var org = scope("write");
		installed();
		require(permissions.hasPermission(CONFIGURE) && edit != null && edit.profile() != null, "缺少炉批规则发布权限或原正文");
		long anchor = codec.id(anchorId);
		long actor = SecurityUtils.getUser().getId();
		String request = request(edit.requestId());
		String fingerprint = lockOriginal(org, anchor, actor, "WEB", request, edit);
		var original = store.original(org, request);
		if (original != null) {
			return replay(original, actor, "WEB", fingerprint, Profile.class);
		}
		var site = basis.site(org, basis.dispatch(org, anchor, false));
		var edited = edit.profile();
		codec.code(edited.programCode(), "实际加工程序号", 100);
		codec.code(edited.programVersion(), "实际程序版本", 100);
		require(edited.capacity() > 0 && edited.minimumSeconds() > 0 && edited.revision() >= 0
				&& edited.revision() < Integer.MAX_VALUE, "请填写容量、净加工时限和原规则修订");
		lockProfile(org, site);
		var current = read(store.profile(org, site), Profile.class);
		require((current == null ? 0 : current.revision()) == edited.revision(), "炉批规则已有新修订，请刷新");
		var published = new Profile(edited.revision() + 1, edited.programCode(), edited.programVersion(),
				edited.capacity(), edited.minimumSeconds(), edited.enabled());
		store.publish(org, site, published.revision(), codec.snapshot(published));
		remember(org, anchor, actor, "WEB", request, "PROFILE", fingerprint, edit, published);
		return published;
	}

	/**
	 * 先核同一原号，按原修订执行单次实物动作。POST 整体成功后才生成可回查报工回执。
	 * @param anchorId 当前实际工位派工入口
	 * @param command 原号、原状态修订及实际观察
	 * @param channel 由端侧控制器确认的实名报工渠道
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
	public Receipt apply(String anchorId, Command command, MesReportChannelEnum channel) {
		var org = scope("write");
		installed();
		requireChannel(channel);
		require(permissions.hasPermission(permission(channel)) && command != null && command.action() != null,
				"缺少此终端炉批权限或实际动作");
		long anchor = codec.id(anchorId);
		var user = SecurityUtils.getUser();
		String request = request(command.requestId());
		String fingerprint = lockOriginal(org, anchor, user.getId(), channel.name(), request, command);
		var old = store.original(org, request);
		if (old != null) {
			return replay(old, user.getId(), channel.name(), fingerprint, Receipt.class);
		}
		var row = basis.dispatch(org, anchor, false);
		require(basis.assigned(row, user.getUsername()), "当前作业员未归属此实际工位派工");
		var site = basis.site(org, row);
		var applied = command.action() == Action.CREATE
				? create(org, row, site, command, user.getUsername(), channel)
				: operate(org, site, command, user.getUsername(), channel);
		var receipt = new Receipt(request, Long.toString(applied.id()), command.action(), applied.revision());
		remember(org, anchor, user.getId(), channel.name(), request, command.action().name(), fingerprint, command, receipt);
		return receipt;
	}

	private Applied create(Scope org, MesTaskArrangeEntity anchor, Site site, Command command, String actor,
			MesReportChannelEnum channel) {
		require(command.batchId() == null && command.expectedRevision() == 0, "新炉批应由实际设备创建新原号");
		store.lock(key("DEVICE", org, site.device()));
		lockProfile(org, site);
		require(store.active(org, site.device()) == null, "该设备还有未完成装卸的炉批");
		var profile = read(store.profile(org, site), Profile.class);
		require(profile != null && profile.enabled(), "实际设备及节点尚无启用的已发布炉批规则");
		var opening = basis.dispatch(org, anchor.getId(), true);
		require(basis.assigned(opening, actor), "当前作业员未归属炉批的开炉派工");
		var actual = basis.standard(org, opening, channel, false);
		require(site.equals(actual.site()), "已接收工位、设备或节点已变化");
		long id = IdWorker.getId();
		store.create(org, new BatchRow(id, anchor.getId(), "FUR-" + id, site, 1, codec.snapshot(profile),
				actual.key(), codec.snapshot(actual.parameters()), null));
		return new Applied(id, 1);
	}

	private Applied operate(Scope org, Site site, Command command, String actor, MesReportChannelEnum channel) {
		var batch = requireBatch(org, codec.id(command.batchId()), true);
		require(site.equals(batch.site()), "炉批与当前实际设备、工位或原稳定节点不一致");
		require(command.expectedRevision() == batch.revision() && batch.revision() < Integer.MAX_VALUE,
				"炉批状态已有变化，请先读取实际炉批");
		var members = store.members(org, batch.id());
		var old = batch.progress();
		var profile = read(batch.profile(), Profile.class);
		var now = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS);
		Progress next = switch (command.action()) {
			case LOAD -> load(org, batch, members, profile, command, actor, channel);
			case REMOVE -> remove(org, batch, members, command);
			case START, RESUME -> {
				stage(batch, command.action() == Action.START ? "LOADING" : "PAUSED");
				process.requireProgram(command, profile);
				validateLoaded(org, batch, members, channel);
				yield process.run(old, LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS));
			}
			case PAUSE -> {
				stage(batch, "RUNNING");
				yield process.pause(old, now, reason(command));
			}
			case FINISH -> {
				stage(batch, "RUNNING");
				yield process.end(old, now, profile, list(batch.parameters(), PARAMETERS), command, false, null);
			}
			case ABORT -> {
				stage(batch, "RUNNING", "PAUSED");
				yield process.end(old, now, profile, List.of(), command, true, reason(command));
			}
			case UNLOAD -> unload(org, batch, members, command);
			case POST -> post(org, batch, members, command, actor, channel);
			case CANCEL -> {
				stage(batch, "LOADING");
				require(members.stream().noneMatch(member -> "LOADED".equals(member.status())), "请实物卸回全部已装成员再取消");
				yield process.advance(old, "CANCELLED", reason(command));
			}
			case CREATE -> throw new IllegalStateException("新炉批必须沿实际设备创建");
		};
		store.progress(org, batch, next);
		return new Applied(batch.id(), batch.revision() + 1);
	}

	/** 每个扫码标签及全量采用原生前序校验，容量使用同一批确定的整件单位。 */
	private Progress load(Scope org, BatchRow batch, List<MemberRow> members, Profile profile, Command command,
			String actor, MesReportChannelEnum channel) {
		stage(batch, "LOADING");
		require(command.quantity() != null && command.quantity() > 0, "请输入实际装炉正整数件数");
		String label = codec.code(command.identifier(), "现场实扫标识", 100);
		long occupied = members.stream().filter(m -> "LOADED".equals(m.status())).mapToLong(MemberRow::quantity).sum();
		require(occupied + command.quantity() <= profile.capacity(), "实际装炉件数超过本炉冻结容量");
		require(members.stream().noneMatch(m -> "LOADED".equals(m.status()) && label.equals(m.identifier())),
				"该标识已经装入本炉");
		var arrange = basis.dispatch(org, codec.id(command.arrangeId()), true);
		require(basis.assigned(arrange, actor), "请由来源派工实际作业员装炉");
		match(batch, basis.standard(org, arrange, channel, false));
		var origin = basis.source(arrange, label, command.quantity());
		store.load(org, batch.id(), new Load(IdWorker.getId(), arrange.getId(), arrange.getCode(), arrange.getTaskCode(),
				arrange.getProduceTaskCode(), arrange.getSourceRouteNodeCode(), origin.traveler(), label,
				codec.snapshot(origin.reports()), command.quantity(), codec.snapshot(basis.view(arrange, batch.site().route()))));
		return process.advance(batch.progress(), "LOADING", null);
	}

	private Progress remove(Scope org, BatchRow batch, List<MemberRow> members, Command command) {
		stage(batch, "LOADING");
		var member = member(members, command.memberId(), "LOADED");
		String reason = reason(command);
		store.remove(org, batch.id(), member.id());
		return process.advance(batch.progress(), "LOADING", reason);
	}

	/** 各成员由其作业员装炉。开炉时按工单锁排序重核成员事实，炉批操作者沿自己的派工办理。 */
	private void validateLoaded(Scope org, BatchRow batch, List<MemberRow> members, MesReportChannelEnum channel) {
		var loaded = members.stream().filter(m -> "LOADED".equals(m.status())).toList();
		require(!loaded.isEmpty(), "炉批尚未装入实际实物");
		loaded.stream().map(m -> read(m.dispatch(), Dispatch.class).taskCode()).distinct().sorted()
				.forEach(productionMutex::lock);
		Map<Long, MesTaskArrangeEntity> checked = new HashMap<>();
		for (var member : loaded) {
			var arrange = checked.computeIfAbsent(member.arrangeId(), id -> {
				var current = basis.dispatch(org, id, true);
				match(batch, basis.standard(org, current, channel, true));
				return current;
			});
			sameSource(member, basis.source(arrange, member.identifier(), member.quantity()));
		}
	}

	/** 经实际扫码整份卸炉。最后一份实卸后释放设备，其余成员仍按原炉批报工。 */
	private Progress unload(Scope org, BatchRow batch, List<MemberRow> members, Command command) {
		stage(batch, "ENDED");
		var member = member(members, command.memberId(), "LOADED");
		require(member.identifier().equals(command.identifier()), "实扫出炉标识与原装炉实物不一致");
		Integer good = command.goodQuantity();
		require(good != null && good >= 0 && good <= member.quantity()
				&& ("PASS".equals(batch.progress().outcome()) || good == 0), "出炉数量不符或异常炉批仍有良品");
		String defect = null;
		String accounting = null;
		if (good < member.quantity()) {
			require(permissions.hasPermission(NG), "当前岗位无实际不良报工权限");
			defect = codec.code(command.defectCode(), "原不良品项", 100);
			String selected = defect;
			require(defects.defects(org.tenant(), org.factory()).stream().anyMatch(d -> selected.equals(d.code())),
					"请选择实际工厂启用的不良品项");
			accounting = command.accountingMode();
			require(accounting != null && ACCOUNTING.contains(accounting), "请选择实际的不良耗料依据");
		}
		store.unload(org, batch.id(), member.id(), good, defect, accounting);
		boolean stillLoaded = members.stream().anyMatch(m -> m.id() != member.id() && "LOADED".equals(m.status()));
		return process.advance(batch.progress(), stillLoaded ? "ENDED" : "AWAITING_POST", batch.progress().reason());
	}

	/** 原良品请求锁先于工单锁。原不良、良品、成员和计划待发同一事务。 */
	private Progress post(Scope org, BatchRow batch, List<MemberRow> members, Command command, String actor,
			MesReportChannelEnum channel) {
		stage(batch, "ENDED", "AWAITING_POST");
		var member = member(members, command.memberId(), "UNLOADED");
		int good = member.goodQuantity();
		int ng = member.quantity() - good;
		String goodRequest = "F514-G-" + member.id();
		if (good > 0) {
			reportCommands.lockRequests(List.of(goodRequest));
		}
		require(ng == 0 || permissions.hasPermission(NG), "当前岗位无实际不良报工权限");
		var arrange = basis.dispatch(org, member.arrangeId(), true);
		require(basis.assigned(arrange, actor), "请由来源派工实际作业员提交原报工");
		match(batch, basis.standard(org, arrange, channel, false));
		sameSource(member, basis.source(arrange, member.identifier(), member.quantity()));
		store.beginPosting(org, batch.id(), member.id());
		Long badId = ng == 0 ? null : postNg(org, arrange, member, ng);
		Long goodId = good == 0 ? null : postGood(arrange, member, good, goodRequest, channel);
		store.recordPosting(org, batch.id(), member.id(), goodId, badId);
		boolean finished = members.stream().filter(m -> m.id() != member.id())
				.allMatch(m -> Set.of("REMOVED", "POSTED").contains(m.status()));
		return process.advance(batch.progress(), finished ? "CLOSED" : batch.progress().status(), batch.progress().reason());
	}

	private Long postNg(Scope org, MesTaskArrangeEntity arrange, MemberRow member, int quantity) {
		String request = "F514-N-" + member.id();
		var command = new MesTaskReportUnqualifiedVO();
		command.setRequestId(request);
		command.setArrangeCode(arrange.getCode());
		command.setTransferCode(member.identifier());
		command.setUnPassNum(BigDecimal.valueOf(quantity));
		command.setUnqualifiedType(member.defect());
		command.setMaterialAccountingMode(member.accounting());
		reports.unqualifiedInProductionTransaction(command);
		var original = unqualified.getOne(new LambdaQueryWrapper<MesTaskReportUnqualifiedEntity>()
				.eq(MesTaskReportUnqualifiedEntity::getTenantId, org.tenant())
				.eq(MesTaskReportUnqualifiedEntity::getFactoryCode, org.factory())
				.eq(MesTaskReportUnqualifiedEntity::getRequestId, request));
		require(original != null && original.getId() != null, "炉批原不良账无法回读，整笔报工回滚");
		return original.getId();
	}

	private Long postGood(MesTaskArrangeEntity arrange, MemberRow member, int quantity, String request,
			MesReportChannelEnum channel) {
		var command = new MesTaskReportVO();
		command.setRequestId(request);
		command.setArrangeCode(arrange.getCode());
		command.setTransferCode(member.identifier());
		command.setPassNum(BigDecimal.valueOf(quantity));
		command.setWorksiteCode(arrange.getActualWorksiteCode());
		command.setDeviceCode(arrange.getPlannedDeviceCode());
		reports.reportInProductionTransaction(command, channel);
		require(command.getReportId() != null, "炉批原良品账无法回读，整笔报工回滚");
		return command.getReportId();
	}

	private void match(BatchRow batch, MesFurnaceBasis.Standard actual) {
		require(batch.site().equals(actual.site()) && batch.standardKey().equals(actual.key()),
				"成员实际设备、节点、计量或原发布参数版本不兼容");
	}

	private void sameSource(MemberRow member, MesFurnaceBasis.Source now) {
		require(Objects.equals(member.traveler(), now.traveler())
				&& list(member.sources(), SOURCE_IDS).equals(now.reports()), "原装炉来源已变化，请核对质量与前序原件");
	}

	private MemberRow member(List<MemberRow> members, String id, String expected) {
		long selected = codec.id(id);
		var row = members.stream().filter(m -> m.id() == selected).findFirst().orElse(null);
		require(row != null && expected.equals(row.status()), "本炉成员或当时实物状态已变化");
		return row;
	}

	private void stage(BatchRow batch, String... expected) {
		require(List.of(expected).contains(batch.progress().status()), "当前炉批阶段不支持该动作");
	}

	private Batch view(Scope org, BatchRow row) {
		var progress = row.progress();
		var members = store.members(org, row.id()).stream().map(m -> new Member(Long.toString(m.id()),
				read(m.dispatch(), Dispatch.class), m.identifier(), list(m.sources(), SOURCE_IDS), m.quantity(),
				m.status(), m.goodQuantity(), m.defect(), m.goodReport(), m.goodStatus(), m.effectiveGood(), m.ngReport())).toList();
		return new Batch(Long.toString(row.id()), row.code(), row.site().device(), row.site().worksite(),
				Long.toString(row.site().route()), row.site().node(), progress.status(), row.revision(),
				read(row.profile(), Profile.class), time(progress.started()), time(progress.ended()),
				process.actualSeconds(progress, LocalDateTime.now()), progress.outcome(), progress.reason(),
				list(row.parameters(), PARAMETERS),
				list(progress.readings(), READINGS), members, store.operations(org, row.id()));
	}

	private BatchRow requireBatch(Scope org, long id, boolean lock) {
		var row = store.batch(org, id, lock);
		require(row != null, "当前工厂未找到实际炉批原单");
		return row;
	}

	private String lockOriginal(Scope org, long anchor, long actor, String channel, String request, Object command) {
		String raw = codec.snapshot(List.of(org, Long.toString(anchor), Long.toString(actor), channel, command));
		require(raw.length() <= 131072, "炉批命令超出允许的原文容量");
		store.lock("MES_FURNACE_514:REQUEST:" + org.tenant() + ":" + request);
		return codec.fingerprint("MES_FURNACE_COMMAND_V1", raw);
	}

	private void remember(Scope org, long anchor, long actor, String channel, String request, String operation,
			String fingerprint, Object command, Object result) {
		String archive = codec.snapshot(Map.of("anchorId", Long.toString(anchor), "command", command, "result", result));
		store.remember(org, request, actor, channel, operation, fingerprint, archive);
	}

	private <T> T replay(CommandRow row, long actor, String channel, String fingerprint, Class<T> type) {
		require(actor == row.actor() && channel.equals(row.channel()) && fingerprint.equals(row.fingerprint()),
				"原请求号已用于不同的业务、人员或入口");
		return result(row, type);
	}

	private <T> T result(CommandRow row, Class<T> type) {
		try {
			return json.treeToValue(codec.objectDocument(row.receipt(), 256 * 1024).required("result"), type);
		}
		catch (JsonProcessingException failure) {
			throw new CheckedException("炉批原回执无法完整回读", failure);
		}
	}

	private <T> T read(String raw, Class<T> type) {
		try {
			return raw == null ? null : json.readValue(raw, type);
		}
		catch (JsonProcessingException failure) {
			throw new CheckedException("炉批原件无法完整回读", failure);
		}
	}

	private <T> List<T> list(String raw, TypeReference<List<T>> type) {
		try {
			return json.readValue(raw, type);
		}
		catch (JsonProcessingException failure) {
			throw new CheckedException("炉批原明细无法完整回读", failure);
		}
	}

	private void installed() {
		require(store.installed(), "当前数据库尚未完整启用炉批作业");
	}

	private Scope scope(String level) {
		String factory = access.require(level);
		return new Scope(TenantContextHolder.getTenantId(), factory);
	}

	/** 未能确认写授权时收起写入口，读取授权及已核实的历史仍有效。 */
	private boolean writeAuthorized(Scope org) {
		try {
			return org.factory().equals(access.require("write"));
		}
		catch (CheckedException unavailable) {
			return false;
		}
	}

	private boolean assignedOperator(MesTaskArrangeEntity arrange, MesReportChannelEnum channel, String actor) {
		return permissions.hasPermission(permission(channel)) && basis.assigned(arrange, actor);
	}

	private boolean configurationPermission(MesReportChannelEnum channel) {
		return channel == MesReportChannelEnum.STATION && permissions.hasPermission(CONFIGURE);
	}

	private boolean enabled(Profile profile) {
		return profile != null && profile.enabled();
	}

	private void requireChannel(MesReportChannelEnum channel) {
		require(channel == MesReportChannelEnum.STATION || channel == MesReportChannelEnum.MOBILE,
				"炉批应由获授权的工站或移动端办理");
	}

	private String permission(MesReportChannelEnum channel) {
		return channel == MesReportChannelEnum.MOBILE ? "mesStationPass:report" : "mesTaskReport:report";
	}

	private void lockProfile(Scope org, Site site) {
		store.lock(key("PROFILE", org, site));
	}

	private String key(String group, Scope org, Object owner) {
		return "MES_FURNACE_514:" + group + ":" + codec.snapshot(List.of(org, owner));
	}

	private String request(String value) {
		require(value != null && value.matches("[A-Za-z0-9_-]{16,64}"), "炉批永久请求号无效");
		return value;
	}

	private String reason(Command command) {
		return codec.code(command.reason(), "实际操作原因", 500);
	}

	private String time(LocalDateTime value) {
		return value == null ? null : value.toString();
	}

	/** 动作提交时的批次和版本，原号回读保持同一结果。 */
	private record Applied(long id, int revision) {
	}
}
