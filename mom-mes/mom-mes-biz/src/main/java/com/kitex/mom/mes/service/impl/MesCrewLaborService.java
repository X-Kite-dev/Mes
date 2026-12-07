package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.component.PermissionService;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mdm.entity.MdmEmployeeTeamEntity;
import com.kitex.mom.mdm.entity.MdmTeamEntity;
import com.kitex.mom.mdm.feign.RemoteTeamService;
import com.kitex.mom.mes.dto.MesCrewLaborDTO.Action;
import com.kitex.mom.mes.dto.MesCrewLaborDTO.Command;
import com.kitex.mom.mes.dto.MesCrewLaborDTO.Crew;
import com.kitex.mom.mes.dto.MesCrewLaborDTO.CrewLedgerRow;
import com.kitex.mom.mes.dto.MesCrewLaborDTO.CrewOption;
import com.kitex.mom.mes.dto.MesCrewLaborDTO.Dispatch;
import com.kitex.mom.mes.dto.MesCrewLaborDTO.Page;
import com.kitex.mom.mes.dto.MesCrewLaborDTO.Receipt;
import com.kitex.mom.mes.dto.MesCrewLaborDTO.Source;
import com.kitex.mom.mes.dto.MesCrewLaborDTO.Workbench;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskExecutionSegmentEntity;
import com.kitex.mom.mes.mapper.MesCrewLaborStore;
import com.kitex.mom.mes.mapper.MesLaborEntryMapper;
import com.kitex.mom.mes.mapper.MesTaskArrangeMapper;
import com.kitex.mom.mes.mapper.MesTaskExecutionSegmentMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/** 现场准备的实际开始和关闭，以及开工前核定的班组归属。个人工时仍走原工时审批。 */
@Service
@RequiredArgsConstructor
public class MesCrewLaborService {

	private static final String SUBMIT = "mesLabor:submit";
	private static final String REVIEW = "mesLabor:review";
	private static final String MDM_CREW_READ = "mdm_mdmTeam_view";
	private static final String SETUP = "SETUP";
	private static final String RUN = "RUN";
	private static final String OPEN = "OPEN";
	private static final String CLOSED = "CLOSED";
	private static final String RECEIVED = "RECEIVE";
	private static final String PAUSED = "PAUSE";
	private static final int PAGE_SIZE = 30;

	private final MesActualFactoryAccessService access;
	private final PermissionService permissions;
	private final RemoteTeamService teams;
	private final MesTaskArrangeMapper arrangements;
	private final MesTaskExecutionSegmentMapper segments;
	private final MesLaborEntryMapper locks;
	private final MesExecutionTaskLock taskLock;
	private final MesTerminalExecutionGuard terminal;
	private final MesCrewLaborStore store;
	private final MesPhysicalTransformCodec codec;

	/** 查看实际派工下的准备、加工、人员及当前审核数量。工长以外岗位只看本人申报明细。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Workbench workbench(String arrangeId, long sourcePage, long entryPage) {
		var org = scope("read");
		var user = SecurityUtils.getUser();
		var arrange = dispatch(org, codec.id(arrangeId), false);
		checkPage(sourcePage);
		checkPage(entryPage);
		boolean installed = store.installed();
		boolean submit = permissions.hasPermission(SUBMIT);
		boolean review = permissions.hasPermission(REVIEW);
		var head = latest(arrange, false);
		var open = head != null && OPEN.equals(head.getStatus()) ? head : null;
		var active = open != null && SETUP.equals(open.getSegmentType()) && installed
				&& store.recordedSetup(arrange, open.getId()) ? open : null;
		boolean assigned = member(arrange.getWorkerCode(), user.getUsername());
		boolean begin = installed && submit && assigned && open == null && canPrepare(arrange);
		boolean manage = installed && submit && assigned && active != null && member(active.getWorkerCodes(), user.getUsername());
		boolean bind = installed && bindPermission() && canBind(arrange, head);
		var crew = installed ? store.crew(org.tenant(), org.factory(), arrange.getId()).orElse(null) : null;
		var paged = segments.selectPage(new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(sourcePage, PAGE_SIZE),
				segmentScope(arrange).orderByDesc(MesTaskExecutionSegmentEntity::getSegmentNo));
		var sources = paged.getRecords().stream()
				.map(segment -> source(segment, submit, user.getUsername())).toList();
		return new Workbench(installed, user.getId().toString(), submit, review, bind, begin, manage,
				view(arrange), crew, active == null ? null : source(active, submit, user.getUsername()),
				new Page<>(sources, paged.getTotal()),
				store.entries(org.tenant(), org.factory(), arrange.getId(), review ? null : user.getId(), entryPage,
						installed),
				store.totals(org.tenant(), org.factory(), arrange.getId(), installed));
	}

	/** 只列出当前工厂拥有原派工全部成员的班组候选。组内其他成员不从 MES 返回。 */
	@Transactional(readOnly = true)
	public List<CrewOption> crews(String arrangeId) {
		var org = scope("read");
		installed();
		var arrange = dispatch(org, codec.id(arrangeId), false);
		require(bindPermission() && canBind(arrange, latest(arrange, false)), "准备或开工发生前才可核定派工班组");
		return matchingCrews(org, arrange, null).stream()
				.map(team -> new CrewOption(team.getId().toString(), team.getCode(), team.getName()))
				.sorted(Comparator.comparing(CrewOption::code).thenComparing(CrewOption::id)).toList();
	}

	/** 按原班组和包含首尾日期的时间窗核对有效人秒，再沿各行回到实际派工。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Page<CrewLedgerRow> ledger(String teamId, LocalDate from, LocalDate through, long page) {
		var org = scope("read");
		installed();
		require(permissions.hasPermission(REVIEW), "当前岗位无班组工时核对权限");
		require(from != null && through != null && !through.isBefore(from)
				&& from.getYear() >= 1 && through.getYear() <= 9998, "请选择有效的开始和结束日期");
		checkPage(page);
		return store.ledger(org.tenant(), org.factory(), codec.id(teamId), from.atStartOfDay(),
				through.plusDays(1).atStartOfDay(), page);
	}

	/** 同一实名和工厂按原号查询，不以当前派工状态覆盖首次正确执行结果。 */
	@Transactional(readOnly = true)
	public Receipt receipt(String arrangeId, String requestId) {
		var org = scope("read");
		installed();
		codec.id(arrangeId);
		var original = store.original(org.tenant(), org.factory(), request(requestId)).orElse(null);
		if (original == null) {
			return null;
		}
		require(original.actorId() == SecurityUtils.getUser().getId() && arrangeId.equals(original.receipt().arrangeId()),
				"原操作并非当前实名和派工");
		return original.receipt();
	}

	/**
	 * 先核同原号，再按真实派工锁及原事实段办理，首次动作和永久回执同事务。
	 * @param arrangeId 当前原派工 ID 文本
	 * @param command 班组核定或实际准备动作的首次正文
	 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public Receipt apply(String arrangeId, Command command) {
		var org = scope("write");
		installed();
		require(command != null && command.action() != null, "请选择实际准备或班组操作");
		boolean bind = command.action() == Action.BIND_CREW;
		require(bind ? bindPermission() : permissions.hasPermission(SUBMIT), "当前岗位没有该工时动作权限");
		var user = SecurityUtils.getUser();
		long id = codec.id(arrangeId);
		String request = request(command.requestId());
		require(StrUtil.isNotBlank(command.reason()) && command.reason().trim().length() <= 500,
				"请填写 500 字以内的实际办理依据");
		String fingerprint = codec.fingerprint("MES_CREW_LABOR_515_V1",
				codec.snapshot(List.of(arrangeId, user.getId().toString(), command)));
		locks.lockKey("MES-CREW-LABOR-REQUEST:" + org.tenant() + ":" + org.factory() + ":" + request);
		var original = store.original(org.tenant(), org.factory(), request).orElse(null);
		if (original != null) {
			require(original.actorId() == user.getId() && fingerprint.equals(original.fingerprint()),
					"原号已用于其他人员、派工或不一致的操作正文");
			return original.receipt();
		}
		var arrange = dispatch(org, id, true);
		String reason = command.reason().trim();
		Receipt receipt = bind ? bindCrew(org, arrange, command) : prepare(arrange, command, user.getUsername(), reason);
		store.insertOriginal(arrange, user.getId(), user.getUsername(), receipt, fingerprint, reason);
		return receipt;
	}

	private Receipt bindCrew(Scope org, MesTaskArrangeEntity arrange, Command command) {
		require(command.segmentId() == null && command.expectedCrewRevision() != null
				&& command.expectedCrewRevision() >= 0 && command.expectedCrewRevision() < Integer.MAX_VALUE
				&& canBind(arrange, latest(arrange, true)), "准备或开工已发生，或班组核定原修订无效");
		var crew = store.crew(org.tenant(), org.factory(), arrange.getId()).orElse(null);
		int revision = crew == null ? 0 : crew.revision();
		require(command.expectedCrewRevision() == revision, "班组修订已变化，请重读办理");
		long teamId = codec.id(command.teamId());
		var candidates = matchingCrews(org, arrange, teamId);
		require(candidates.size() == 1, "所选班组未唯一覆盖本厂实际派工人员");
		var chosen = candidates.get(0);
		store.insertCrew(arrange, revision + 1, teamId, chosen.getCode(), chosen.getName());
		return new Receipt(command.requestId(), arrange.getId().toString(), command.action(), null, revision + 1);
	}

	/** 准备采用原工序已有的段账。准备期间不启动正常加工，结束后个人可申报实际区间。 */
	private Receipt prepare(MesTaskArrangeEntity arrange, Command command, String worker, String reason) {
		require(command.teamId() == null && command.expectedCrewRevision() == null,
				"现场准备动作不能同时改绑班组");
		require(member(arrange.getWorkerCode(), worker), "当前人员未归属原派工");
		var head = latest(arrange, true);
		var now = LocalDateTime.now().truncatedTo(ChronoUnit.MICROS);
		long segmentId;
		if (command.action() == Action.BEGIN_SETUP) {
			require(command.segmentId() == null && canPrepare(arrange) && (head == null || !OPEN.equals(head.getStatus())),
					"原派工应已接收或有实际暂停，并且没有未关闭的时间段");
			terminal.assertUnoccupied(arrange);
			segmentId = begin(arrange, head, now);
		}
		else {
			require(head != null && head.getId().equals(codec.id(command.segmentId())) && OPEN.equals(head.getStatus())
					&& SETUP.equals(head.getSegmentType()) && member(head.getWorkerCodes(), worker)
					&& store.recordedSetup(arrange, head.getId()), "未找到当前归属的原准备段");
			finish(head, now, command.action() == Action.CANCEL_SETUP, reason);
			segmentId = head.getId();
		}
		return new Receipt(command.requestId(), arrange.getId().toString(), command.action(), Long.toString(segmentId), null);
	}

	private long begin(MesTaskArrangeEntity arrange, MesTaskExecutionSegmentEntity previous, LocalDateTime now) {
		int sequence = previous == null ? 1 : Math.addExact(previous.getSegmentNo(), 1);
		require(previous == null || previous.getEndTime() != null && !now.isBefore(previous.getEndTime()),
				"现场时刻早于原时间段结束，请核对实际时钟");
		var segment = new MesTaskExecutionSegmentEntity().setArrangeId(arrange.getId()).setArrangeCode(arrange.getCode())
				.setSegmentNo(sequence).setSegmentType(SETUP).setStartTime(now).setStatus(OPEN).setSampleEligible(true)
				.setTaskCode(arrange.getTaskCode()).setProduceTaskCode(arrange.getProduceTaskCode())
				.setProcessCode(arrange.getRouteCode()).setMaterialCode(arrange.getMatCode())
				.setStationCode(arrange.getActualWorksiteCode()).setDeviceCode(arrange.getPlannedDeviceCode())
				.setWorkerCodes(arrange.getWorkerCode()).setFactoryCode(arrange.getFactoryCode());
		segment.setTenantId(arrange.getTenantId());
		require(segments.insert(segment) == 1 && segment.getId() != null, "准备时间段未保存");
		return segment.getId();
	}

	private void finish(MesTaskExecutionSegmentEntity segment, LocalDateTime now, boolean cancel, String reason) {
		require(!now.isBefore(segment.getStartTime()), "现场时刻早于准备开始，请核对实际时钟");
		long seconds = Duration.between(segment.getStartTime(), now).getSeconds();
		require(cancel || seconds > 0, "准备实际时长须达到一秒");
		segment.setStatus(cancel ? "CANCELLED" : CLOSED).setEndTime(now).setDurationSeconds(seconds)
				.setCloseReason(cancel ? "SETUP_CANCEL" : "SETUP_FINISH").setSampleEligible(!cancel);
		if (cancel) {
			segment.setExclusionReason(reason);
		}
		require(segments.updateById(segment) == 1, "原准备时间段未关闭");
	}

	private List<MdmTeamEntity> matchingCrews(Scope org, MesTaskArrangeEntity arrange, Long teamId) {
		var response = teams.scopedCrewDetails(org.factory(), teamId);
		require(response != null && response.isOk() && response.getData() != null, "班组档案暂不可读取，请核对档案权限");
		var requiredWorkers = workerCodes(arrange.getWorkerCode());
		return response.getData().stream()
				.filter(team -> validCrew(org, team, teamId, requiredWorkers))
				.toList();
	}

	/** 信任当前租户和工厂下的主档 ID 及实际成员，终端传来的名称不参与登记。 */
	private boolean validCrew(Scope org, MdmTeamEntity team, Long requested, Set<String> requiredWorkers) {
		if (team == null || team.getId() == null || team.getId() <= 0
				|| (requested != null && !requested.equals(team.getId()))
				|| !Objects.equals(team.getTenantId(), org.tenant()) || !org.factory().equals(team.getFactoryCode())
				|| StrUtil.hasBlank(team.getCode(), team.getName()) || team.getCode().length() > 100
				|| team.getName().length() > 200 || team.getMdmEmployeeTeamList() == null || requiredWorkers.isEmpty()) {
			return false;
		}
		Set<String> registered = team.getMdmEmployeeTeamList().stream()
				.filter(row -> row != null && Objects.equals(row.getTenantId(), org.tenant())
						&& team.getId().equals(row.getTeamId()) && row.getEmployeeId() != null && row.getEmployeeId() > 0
						&& !Boolean.FALSE.equals(row.getStatus()) && StrUtil.isNotBlank(row.getEmployeeCode()))
				.map(MdmEmployeeTeamEntity::getEmployeeCode).collect(Collectors.toUnmodifiableSet());
		return registered.containsAll(requiredWorkers);
	}

	private boolean canPrepare(MesTaskArrangeEntity arrange) {
		if (StrUtil.isBlank(arrange.getActualWorksiteCode()) || workerCodes(arrange.getWorkerCode()).isEmpty()) {
			return false;
		}
		var nativeRun = segmentScope(arrange).eq(MesTaskExecutionSegmentEntity::getSegmentType, RUN);
		if (RECEIVED.equals(arrange.getStatus())) {
			return arrange.getStartTime() == null && !store.hasHistory(arrange.getId(), RUN);
		}
		if (!PAUSED.equals(arrange.getStatus())) {
			return false;
		}
		var lastRun = segments.selectOne(nativeRun.orderByDesc(MesTaskExecutionSegmentEntity::getSegmentNo).last("LIMIT 1"));
		return lastRun != null && MesLaborService.validWindow(lastRun);
	}

	private boolean canBind(MesTaskArrangeEntity arrange, MesTaskExecutionSegmentEntity latest) {
		return latest == null && RECEIVED.equals(arrange.getStatus()) && arrange.getStartTime() == null
				&& !StrUtil.hasBlank(arrange.getShiftCode(), arrange.getActualWorksiteCode())
				&& !workerCodes(arrange.getWorkerCode()).isEmpty() && !store.hasHistory(arrange.getId(), null);
	}

	private boolean bindPermission() {
		return permissions.hasPermission(REVIEW) && permissions.hasPermission(MDM_CREW_READ);
	}

	private Source source(MesTaskExecutionSegmentEntity row, boolean submit, String actor) {
		boolean eligible = submit && member(row.getWorkerCodes(), actor) && MesLaborService.validWindow(row)
				&& (RUN.equals(row.getSegmentType()) || SETUP.equals(row.getSegmentType()) && store.setupEligible(row.getId()));
		return new Source(row.getId().toString(), row.getSegmentNo(), row.getSegmentType(), row.getStatus(),
				row.getStartTime().toString(), row.getEndTime() == null ? null : row.getEndTime().toString(),
				row.getWorkerCodes(), eligible);
	}

	private MesTaskArrangeEntity dispatch(Scope org, long id, boolean lock) {
		var control = lock ? taskLock.arrange(id) : null;
		var query = new LambdaQueryWrapper<MesTaskArrangeEntity>().eq(MesTaskArrangeEntity::getId, id)
				.eq(MesTaskArrangeEntity::getTenantId, org.tenant()).eq(MesTaskArrangeEntity::getFactoryCode, org.factory());
		if (lock) {
			query.last("FOR UPDATE");
		}
		var row = arrangements.selectOne(query);
		require(row != null, "当前工厂未找到原派工单");
		if (lock) {
			taskLock.assertArrange(control, row);
		}
		return row;
	}

	private MesTaskExecutionSegmentEntity latest(MesTaskArrangeEntity arrange, boolean lock) {
		return segments.selectOne(segmentScope(arrange).orderByDesc(MesTaskExecutionSegmentEntity::getSegmentNo)
				.last(lock ? "LIMIT 1 FOR UPDATE" : "LIMIT 1"));
	}

	private LambdaQueryWrapper<MesTaskExecutionSegmentEntity> segmentScope(MesTaskArrangeEntity arrange) {
		return new LambdaQueryWrapper<MesTaskExecutionSegmentEntity>()
				.eq(MesTaskExecutionSegmentEntity::getTenantId, arrange.getTenantId())
				.eq(MesTaskExecutionSegmentEntity::getFactoryCode, arrange.getFactoryCode())
				.eq(MesTaskExecutionSegmentEntity::getArrangeId, arrange.getId());
	}

	private Dispatch view(MesTaskArrangeEntity arrange) {
		return new Dispatch(arrange.getId().toString(), arrange.getCode(), arrange.getTaskCode(), arrange.getProduceTaskCode(),
				arrange.getStatus(), arrange.getShiftCode(), arrange.getActualWorksiteCode());
	}

	private boolean member(String codes, String actor) {
		return StrUtil.isNotBlank(actor) && workerCodes(codes).contains(actor);
	}

	private Set<String> workerCodes(String raw) {
		return StrUtil.isBlank(raw) ? Set.of() : Set.copyOf(StrUtil.splitTrim(raw, ','));
	}

	private void checkPage(long page) {
		require(page >= 1 && page <= 100000, "请选择有效页码");
	}

	private void installed() {
		require(store.installed(), "当前数据库尚未启用班组与准备工时");
	}

	private String request(String id) {
		require(id != null && id.matches("[A-Za-z0-9_-]{16,64}"), "工时原操作号无效");
		return id;
	}

	private Scope scope(String mode) {
		String factory = access.require(mode);
		Long tenant = TenantContextHolder.getTenantId();
		require(tenant != null && tenant > 0 && SecurityUtils.getUser() != null, "缺少车间实名和实际组织");
		return new Scope(tenant, factory);
	}

	private record Scope(long tenant, String factory) {
	}
}
