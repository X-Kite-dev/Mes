package com.kitex.mom.mes.mapper;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.dto.MesFurnaceBatchDTO.OperationEntry;
import com.kitex.mom.mes.dto.MesFurnaceBatchDTO.Summary;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

/** 炉批规则、实际作业和原号账。所有查询和命令显式携带租户工厂。 */
@Repository
@RequiredArgsConstructor
public class MesFurnaceBatchStore {

	private final NamedParameterJdbcTemplate jdbc;

	private static final String SCOPED_BATCH = """
			 FROM mom_mes.mes_furnace_batch_514 b
			WHERE b.tenant_id=:tenant AND b.factory_code=:factory
			""";

	private static final String FIND_BATCH = "SELECT b.*" + SCOPED_BATCH;

	private static final String AT_SITE = """
			 AND (b.route_id,b.route_node_code,b.device_code,b.worksite_code)=(:route,:node,:device,:site)
			""";

	private static final String FOR_ARRANGEMENT = """
			 AND (b.anchor_arrange_id=:arrange OR EXISTS (
			     SELECT 1 FROM mom_mes.mes_furnace_member_514 m
			     WHERE (m.tenant_id,m.factory_code,m.batch_id,m.arrange_id)
			         =(b.tenant_id,b.factory_code,b.id,:arrange)
			       AND m.status<>'REMOVED'
			 ))
			""";

	private static final String DEVICE_OCCUPIED = " AND b.status IN ('LOADING','RUNNING','PAUSED','ENDED')";
	private static final String STILL_OPEN = " AND b.status IN ('LOADING','RUNNING','PAUSED','ENDED','AWAITING_POST')";

	private static final RowMapper<BatchRow> BATCH = (rs, index) -> new BatchRow(rs.getLong("id"),
			rs.getLong("anchor_arrange_id"), rs.getString("batch_code"),
			new Site(rs.getLong("route_id"), rs.getString("route_node_code"), rs.getString("device_code"),
					rs.getString("worksite_code")), rs.getInt("revision"), rs.getString("profile"),
			rs.getString("standard_key"), rs.getString("parameters"),
			new Progress(rs.getString("status"), rs.getObject("started_at", LocalDateTime.class),
					rs.getObject("running_since", LocalDateTime.class), rs.getObject("ended_at", LocalDateTime.class),
					rs.getLong("active_seconds"), rs.getString("outcome"), rs.getString("reason"), rs.getString("readings")));

	/** 老库只显示功能尚未启用。已经安装时必须核到实际占用和原报工守卫。 */
	public boolean installed() {
		return Boolean.TRUE.equals(jdbc.getJdbcTemplate().queryForObject(
				"SELECT to_regprocedure('mom_mes.furnace_batch_ready_514()') IS NOT NULL", Boolean.class))
				&& Boolean.TRUE.equals(jdbc.getJdbcTemplate().queryForObject(
						"SELECT mom_mes.furnace_batch_ready_514()", Boolean.class));
	}

	/**
	 * 先于原质量通知和报工副作用提示已入炉标识。数据库写守卫随后还会重核同事务原件。
	 *
	 * @param identifier 已由原报工入口解析的规范标识
	 * @param request 原生良品或不良请求号
	 * @param kind G为良品，N为不良
	 */
	public void assertNativeReport(Scope org, String identifier, String request, String kind) {
		if (identifier == null || identifier.isBlank()
				|| !Boolean.TRUE.equals(jdbc.getJdbcTemplate().queryForObject(
						"SELECT to_regclass('mom_mes.mes_furnace_member_514') IS NOT NULL", Boolean.class))) {
			return;
		}
		Boolean blocked = jdbc.queryForObject("""
				SELECT EXISTS (
				    SELECT 1 FROM mom_mes.mes_furnace_member_514 m
				    WHERE (m.tenant_id,m.factory_code,m.identifier)=(:tenant,:factory,:identifier)
				      AND m.status IN ('LOADED','UNLOADED')
				      AND NOT COALESCE(m.status='UNLOADED' AND m.posting_xid=txid_current()
				        AND :request='F514-' || :kind || '-' || m.id::text,false)
				)
				""", scope(org).addValue("identifier", identifier).addValue("request", request)
				.addValue("kind", kind), Boolean.class);
		if (Boolean.TRUE.equals(blocked)) {
			throw new CheckedException("实物仍归炉批办理，请从原炉批核实出炉并提交报工");
		}
	}

	/** 同租户命令或同设备选组期间的事务锁，冲突方按原号重试。 */
	public void lock(String key) {
		Boolean locked = jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(hashtextextended(:key,0))",
				new MapSqlParameterSource("key", key), Boolean.class);
		if (!Boolean.TRUE.equals(locked)) {
			throw new IllegalStateException("炉批原操作或设备正在办理，请按原号核对后重试");
		}
	}

	/** 本工艺节点在实际资源上的最新发布修订。 */
	public String profile(Scope org, Site site) {
		return first(jdbc.queryForList("""
				SELECT profile::text FROM mom_mes.mes_furnace_profile_514
				WHERE (tenant_id,factory_code,route_id,route_node_code,device_code,worksite_code)
				    =(:tenant,:factory,:route,:node,:device,:site)
				ORDER BY revision DESC LIMIT 1
				""", site(org, site), String.class));
	}

	/** 发布新修订，原炉批仍使用其创建时的规则原件。 */
	public void publish(Scope org, Site site, int revision, String profile) {
		wrote(jdbc.update("""
				INSERT INTO mom_mes.mes_furnace_profile_514
				    (tenant_id,factory_code,route_id,route_node_code,device_code,worksite_code,revision,profile)
				VALUES (:tenant,:factory,:route,:node,:device,:site,:revision,CAST(:profile AS jsonb))
				""", site(org, site).addValue("revision", revision).addValue("profile", profile)));
	}

	/** 在实际组织按炉批 ID 读取。动作办理时取得原行锁。 */
	public BatchRow batch(Scope org, long id, boolean locked) {
		return first(jdbc.query(FIND_BATCH + " AND b.id=:id" + (locked ? " FOR UPDATE" : ""),
				scope(org).addValue("id", id), BATCH));
	}

	/** 查询同厂设备当前唯一占用。末次实卸后设备可另开一炉。 */
	public BatchRow active(Scope org, String device) {
		return first(jdbc.query(FIND_BATCH + " AND b.device_code=:device" + DEVICE_OCCUPIED,
				scope(org).addValue("device", device), BATCH));
	}

	/** 启用工位可接入完全匹配工艺节点、设备和工位的当前在炉原单。 */
	public BatchRow activeAtSite(Scope org, Site site) {
		return first(jdbc.query(FIND_BATCH + AT_SITE + DEVICE_OCCUPIED, site(org, site), BATCH));
	}

	/** 只确认本组织实际设备仍有占用，调用方不读取同设备其它批次的明细。 */
	public boolean deviceOccupied(Scope org, String device) {
		return Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT EXISTS (SELECT 1" + SCOPED_BATCH + " AND b.device_code=:device" + DEVICE_OCCUPIED + ")",
				scope(org).addValue("device", device), Boolean.class));
	}

	/** 在原规则停用后，作业员只能续办其派工直接关联、实际工位仍一致的未办结炉批。 */
	public boolean hasOpenOriginal(Scope org, Site site, long arrangeId) {
		return Boolean.TRUE.equals(jdbc.queryForObject(
				"SELECT EXISTS (SELECT 1" + SCOPED_BATCH + AT_SITE + FOR_ARRANGEMENT + STILL_OPEN + ")",
				site(org, site).addValue("arrange", arrangeId), Boolean.class));
	}

	/** 已实卸待报工也可按原派工续办；本派工仍在炉的原件优先展示。 */
	public BatchRow openOriginal(Scope org, Site site, long arrangeId) {
		return first(jdbc.query(FIND_BATCH + AT_SITE + FOR_ARRANGEMENT + STILL_OPEN
				+ " ORDER BY (b.status='AWAITING_POST'),b.id DESC LIMIT 1",
				site(org, site).addValue("arrange", arrangeId), BATCH));
	}

	/** 入口历史只认本派工原单或实际未撤回成员，独立于当前规则和设备使用状态。 */
	public boolean hasHistory(Scope org, long arrangeId) {
		return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1" + SCOPED_BATCH + FOR_ARRANGEMENT + ")",
				scope(org).addValue("arrange", arrangeId), Boolean.class));
	}

	/** 最近记录沿原派工回查，设备上的其它待报工原件仍归其各自派工。 */
	public List<Summary> recent(Scope org, long arrangeId) {
		return jdbc.query("SELECT b.id,b.batch_code,b.status" + SCOPED_BATCH + FOR_ARRANGEMENT
				+ " ORDER BY b.id DESC LIMIT 20", scope(org).addValue("arrange", arrangeId),
				(rs, row) -> new Summary(rs.getString("id"), rs.getString("batch_code"), rs.getString("status")));
	}

	/** 以已验证的原派工、节点和程序版本开一个实际待装炉批。 */
	public void create(Scope org, BatchRow row) {
		wrote(jdbc.update("""
				INSERT INTO mom_mes.mes_furnace_batch_514
				    (id,tenant_id,factory_code,anchor_arrange_id,route_id,route_node_code,device_code,worksite_code,
				     batch_code,status,revision,profile,standard_key,parameters)
				VALUES (:id,:tenant,:factory,:arrange,:route,:node,:device,:site,:code,'LOADING',1,
				    CAST(:profile AS jsonb),:standard,CAST(:parameters AS jsonb))
				""", site(org, row.site()).addValue("id", row.id()).addValue("arrange", row.anchorId())
				.addValue("code", row.code()).addValue("profile", row.profile()).addValue("standard", row.standardKey())
				.addValue("parameters", row.parameters())));
	}

	/** 旧修订与影响行数同时验证。只修改实际阶段和观察，原配置永久保存。 */
	public void progress(Scope org, BatchRow row, Progress next) {
		wrote(jdbc.update("""
				UPDATE mom_mes.mes_furnace_batch_514
				SET status=:status,revision=revision+1,started_at=:started,running_since=:running,ended_at=:ended,
				    active_seconds=:seconds,outcome=:outcome,reason=:reason,readings=CAST(:readings AS jsonb)
				WHERE (id,tenant_id,factory_code,revision)=(:id,:tenant,:factory,:version)
				""", scope(org).addValue("id", row.id()).addValue("version", row.revision())
				.addValue("status", next.status()).addValue("started", next.started()).addValue("running", next.running())
				.addValue("ended", next.ended()).addValue("seconds", next.seconds()).addValue("outcome", next.outcome())
				.addValue("reason", next.reason()).addValue("readings", next.readings())));
	}

	/** 读取原成员和关联原良品当前账，保留冲销后的原 ID。 */
	public List<MemberRow> members(Scope org, long batch) {
		return jdbc.query("""
				SELECT m.*,g.status AS good_status,trim_scale(g.effective_report_num)::text AS effective_good
				FROM mom_mes.mes_furnace_member_514 m
				LEFT JOIN mom_mes.mes_task_report g ON (g.id,g.tenant_id,g.factory_code)
				    =(m.good_report_id,m.tenant_id,m.factory_code) AND g.del_flag='0'
				WHERE (m.tenant_id,m.factory_code,m.batch_id)=(:tenant,:factory,:batch)
				ORDER BY m.id
				""", scope(org).addValue("batch", batch), (rs, index) -> new MemberRow(rs.getLong("id"),
				rs.getLong("arrange_id"), rs.getObject("traveler_id", Long.class), rs.getString("identifier"),
				rs.getString("source_report_ids"), rs.getInt("quantity"),
				rs.getString("dispatch"), rs.getString("status"), rs.getObject("good_quantity", Integer.class),
				rs.getString("defect_code"), rs.getString("accounting_mode"), rs.getString("good_report_id"),
				rs.getString("good_status"), rs.getString("effective_good"), rs.getString("ng_report_id")));
	}

	/** 放入一份实际独占的生产标识，装载和报工始终关联同一派工。 */
	public void load(Scope org, long batch, Load load) {
		wrote(jdbc.update("""
				INSERT INTO mom_mes.mes_furnace_member_514
				    (id,tenant_id,factory_code,batch_id,arrange_id,arrange_code,task_code,produce_task_code,route_node_code,
				     traveler_id,identifier,source_report_ids,quantity,dispatch,status)
				VALUES (:id,:tenant,:factory,:batch,:arrange,:arrangeCode,:task,:operation,:node,:traveler,
				    :identifier,CAST(:sources AS jsonb),:quantity,CAST(:dispatch AS jsonb),'LOADED')
				""", scope(org).addValue("batch", batch).addValue("id", load.id()).addValue("arrange", load.arrangeId())
				.addValue("arrangeCode", load.arrangeCode()).addValue("task", load.taskCode())
				.addValue("operation", load.operation()).addValue("node", load.node()).addValue("traveler", load.traveler())
				.addValue("identifier", load.identifier()).addValue("sources", load.sources()).addValue("quantity", load.quantity())
				.addValue("dispatch", load.dispatch())));
	}

	/** 开炉前实物卸回，历史原装炉行仍可查。 */
	public void remove(Scope org, long batch, long member) {
		wrote(jdbc.update("""
				UPDATE mom_mes.mes_furnace_member_514 SET status='REMOVED'
				WHERE (tenant_id,factory_code,batch_id,id)=(:tenant,:factory,:batch,:member)
				  AND status='LOADED'
				""", member(org, batch, member)));
	}

	/** 先保存实卸及现场判定，原报工被其他门禁拒绝时仍可查询原出炉。 */
	public void unload(Scope org, long batch, long member, int good, String defect, String accounting) {
		wrote(jdbc.update("""
				UPDATE mom_mes.mes_furnace_member_514
				SET status='UNLOADED',unloaded_at=localtimestamp,good_quantity=:good,
				    defect_code=:defect,accounting_mode=:accounting
				WHERE (tenant_id,factory_code,batch_id,id)=(:tenant,:factory,:batch,:member)
				  AND status='LOADED'
				""", member(org, batch, member).addValue("good", good).addValue("defect", defect)
				.addValue("accounting", accounting)));
	}

	/** 只在本事务给已卸原成员放行对应原生报工，提交之前必须附上实际回执。 */
	public void beginPosting(Scope org, long batch, long member) {
		wrote(jdbc.update("""
				UPDATE mom_mes.mes_furnace_member_514 SET posting_xid=txid_current()
				WHERE (tenant_id,factory_code,batch_id,id)=(:tenant,:factory,:batch,:member)
				  AND status='UNLOADED' AND posting_xid IS NULL
				""", member(org, batch, member)));
	}

	/** 本事务已生成的良品和不良原单与炉批成员一起提交。 */
	public void recordPosting(Scope org, long batch, long member, Long good, Long ng) {
		wrote(jdbc.update("""
				UPDATE mom_mes.mes_furnace_member_514
				SET status='POSTED',posting_xid=NULL,posted_at=localtimestamp,good_report_id=:good,ng_report_id=:ng
				WHERE (tenant_id,factory_code,batch_id,id)=(:tenant,:factory,:batch,:member)
				  AND status='UNLOADED' AND posting_xid=txid_current()
				""", member(org, batch, member).addValue("good", good).addValue("ng", ng)));
	}

	/** 原命令同时保留操作人、终端、原正文和实际受理结果。 */
	public CommandRow original(Scope org, String request) {
		return first(jdbc.query("""
				SELECT actor_id,channel,operation,fingerprint,receipt::text FROM mom_mes.mes_furnace_command_514
				WHERE (tenant_id,factory_code,request_id)=(:tenant,:factory,:request)
				""", scope(org).addValue("request", request),
				(rs, index) -> new CommandRow(rs.getLong("actor_id"), rs.getString("channel"),
						rs.getString("operation"), rs.getString("fingerprint"), rs.getString("receipt"))));
	}

	/** 按炉批结果修订排列办理记录，避免先发后办的请求颠倒实际步骤。 */
	public List<OperationEntry> operations(Scope org, long batch) {
		return jdbc.query("""
				SELECT operation,create_time,actor_id,receipt#>>'{command,reason}' AS reason
				FROM mom_mes.mes_furnace_command_514
				WHERE (tenant_id,factory_code)=(:tenant,:factory) AND receipt#>>'{result,batchId}'=:batch
				ORDER BY receipt#>'{result,revision}',create_time,request_id
				""", scope(org).addValue("batch", Long.toString(batch)),
				(rs, row) -> new OperationEntry(rs.getString("operation"),
						rs.getObject("create_time", LocalDateTime.class).toString(), rs.getString("actor_id"),
						rs.getString("reason")));
	}

	/** 保存动作原号或发布原号。只在实际业务事务成功后交付。 */
	public void remember(Scope org, String request, long actor, String channel, String operation,
			String fingerprint, String receipt) {
		wrote(jdbc.update("""
				INSERT INTO mom_mes.mes_furnace_command_514
				    (tenant_id,factory_code,request_id,actor_id,channel,operation,fingerprint,receipt)
				VALUES (:tenant,:factory,:request,:actor,:channel,:operation,:hash,CAST(:receipt AS jsonb))
				""", scope(org).addValue("request", request).addValue("actor", actor).addValue("channel", channel)
				.addValue("operation", operation).addValue("hash", fingerprint).addValue("receipt", receipt)));
	}

	private static MapSqlParameterSource scope(Scope org) {
		return new MapSqlParameterSource("tenant", org.tenant()).addValue("factory", org.factory());
	}

	private static MapSqlParameterSource site(Scope org, Site site) {
		return scope(org).addValue("route", site.route()).addValue("node", site.node())
				.addValue("device", site.device()).addValue("site", site.worksite());
	}

	private static MapSqlParameterSource member(Scope org, long batch, long member) {
		return scope(org).addValue("batch", batch).addValue("member", member);
	}

	private static void wrote(int rows) {
		if (rows != 1) {
			throw new CheckedException("炉批状态或原件已经变化，请刷新后按原号核对");
		}
	}

	private static <T> T first(List<T> rows) {
		return rows.isEmpty() ? null : rows.get(0);
	}

	/** 从权限服务恢复的实际业务组织。 */
	public record Scope(long tenant, String factory) {
	}

	/** 同批实际资源与路线稳定节点，跨路线版本不共用身份。 */
	public record Site(long route, String node, String device, String worksite) {
	}

	/** 锁定的炉批原行，规则和测量要求为不可改写文本。 */
	public record BatchRow(long id, long anchorId, String code, Site site, int revision, String profile,
			String standardKey, String parameters, Progress progress) {
	}

	/** 炉批可推进的阶段字段。有效秒数只由实际运行区间累加。 */
	public record Progress(String status, LocalDateTime started, LocalDateTime running, LocalDateTime ended,
			long seconds, String outcome, String reason, String readings) {
	}

	/** 已扫码并核原派工的实物装炉事实。 */
	public record Load(long id, long arrangeId, String arrangeCode, String taskCode, String operation, String node,
			Long traveler, String identifier, String sources, int quantity, String dispatch) {
	}

	/** 成员实物原记录及良品账当前有效状态。 */
	public record MemberRow(long id, long arrangeId, Long traveler, String identifier, String sources, int quantity, String dispatch,
			String status, Integer goodQuantity, String defect, String accounting, String goodReport, String goodStatus,
			String effectiveGood, String ngReport) {
	}

	/** 原号重试用的实名、渠道与完整带正文回执。 */
	public record CommandRow(long actor, String channel, String operation, String fingerprint, String receipt) {
	}
}
