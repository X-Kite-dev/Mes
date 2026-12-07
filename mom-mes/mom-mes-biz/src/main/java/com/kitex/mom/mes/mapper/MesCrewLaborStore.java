package com.kitex.mom.mes.mapper;

import com.kitex.mom.mes.dto.MesCrewLaborDTO.Action;
import com.kitex.mom.mes.dto.MesCrewLaborDTO.Crew;
import com.kitex.mom.mes.dto.MesCrewLaborDTO.CrewLedgerRow;
import com.kitex.mom.mes.dto.MesCrewLaborDTO.Entry;
import com.kitex.mom.mes.dto.MesCrewLaborDTO.Page;
import com.kitex.mom.mes.dto.MesCrewLaborDTO.Receipt;
import com.kitex.mom.mes.dto.MesCrewLaborDTO.Total;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** 班组归属、准备动作原账及现行有效工时的分页读模型。 */
@Repository
@RequiredArgsConstructor
public class MesCrewLaborStore {

	private static final int PAGE_SIZE = 30;
	private static final String ENTRY_SCOPE = """
			FROM mom_mes.mes_labor_entry e
			WHERE e.tenant_id=:tenant AND e.factory_code=:factory AND e.arrange_id=:arrange AND e.del_flag='0'
			""";
	private static final String CLASSIFIED_KIND = """
			CASE WHEN e.source_json::jsonb->>'segmentType'='SETUP'
			      AND mom_mes.labor_setup_eligible_515(e.segment_id) THEN 'SETUP' ELSE 'RUN' END
			""";
	private static final String SUMS = """
			COALESCE(SUM(seconds) FILTER (WHERE status IN ('APPROVED','VOID_PENDING')),0)::text AS approved,
			COALESCE(SUM(seconds) FILTER (WHERE status='PENDING'),0)::text AS pending,
			COALESCE(SUM(seconds) FILTER (WHERE status='VOID_PENDING'),0)::text AS void_pending,
			COUNT(DISTINCT worker_id) FILTER (WHERE status IN ('APPROVED','VOID_PENDING')) AS approved_workers
			""";
	private static final String LEDGER = """
			WITH frozen_crew AS (
			    SELECT DISTINCT ON (c.arrange_id) c.*
			    FROM mom_mes.mes_labor_crew_515 c
			    WHERE c.tenant_id=:tenant AND c.factory_code=:factory
			    ORDER BY c.arrange_id,c.revision DESC
			), facts AS (
			    SELECT c.arrange_id,c.shift_code,c.team_code,c.team_name,e.arrange_code,e.task_code,
			           %s AS segment_type,
			           e.worker_id,e.status,
			           EXTRACT(EPOCH FROM LEAST(e.labor_end,:until)-GREATEST(e.labor_start,:from))::bigint AS seconds
			    FROM frozen_crew c
			    JOIN mom_mes.mes_labor_entry e
			      ON (e.tenant_id,e.factory_code,e.arrange_id)=(c.tenant_id,c.factory_code,c.arrange_id)
			    WHERE c.team_id=:team AND e.del_flag='0'
			      AND e.labor_start < :until AND e.labor_end > :from
			      AND e.status IN ('APPROVED','VOID_PENDING','PENDING')
			      AND e.source_json::jsonb->>'workerCodes'=c.worker_codes
			      AND e.source_json::jsonb->>'stationCode'=c.worksite_code
			)
			""".formatted(CLASSIFIED_KIND);

	private final NamedParameterJdbcTemplate db;

	/** 只在实际保护目录存在且就绪时开放新的准备写入。 */
	public boolean installed() {
		return procedureExists("mom_mes.labor_crew_ready_515()")
				&& Boolean.TRUE.equals(db.getJdbcTemplate().queryForObject(
					"SELECT mom_mes.labor_crew_ready_515()", Boolean.class));
	}

	/** 旧预留的 SETUP 记录没有正式装入闭环的凭证。 */
	public boolean setupEligible(long segmentId) {
		return procedureExists("mom_mes.labor_setup_eligible_515(bigint)")
				&& Boolean.TRUE.equals(db.queryForObject("SELECT mom_mes.labor_setup_eligible_515(:segment)",
					new MapSqlParameterSource("segment", segmentId), Boolean.class));
	}

	/** 从实际开始回执判定可办理准备段，旧预留记录仍只读。 */
	public boolean recordedSetup(MesTaskArrangeEntity arrange, long segmentId) {
		var args = scope(arrange.getTenantId(), arrange.getFactoryCode()).addValue("arrange", arrange.getId())
				.addValue("segment", segmentId);
		return Boolean.TRUE.equals(db.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM mom_mes.mes_labor_command_515
				    WHERE (tenant_id,factory_code,arrange_id,segment_id)=(:tenant,:factory,:arrange,:segment)
				      AND action='BEGIN_SETUP')
				""", args, Boolean.class));
	}

	/** 已鉴权的派工主键全库唯一。业务历史即使已归档，仍须阻止重新冒充首次准备或改绑班组。 */
	public boolean hasHistory(long arrangeId, String kind) {
		var args = new MapSqlParameterSource("arrange", arrangeId).addValue("kind", kind);
		return Boolean.TRUE.equals(db.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM mom_mes.mes_task_execution_segment
				    WHERE arrange_id=:arrange AND (CAST(:kind AS text) IS NULL OR segment_type=:kind))
				""", args, Boolean.class));
	}

	/** 在统一的本人时间锁内查重，只返回冲突与否，不返回他厂的记录。 */
	public boolean overlaps(long tenant, long worker, Long entry, LocalDateTime from, LocalDateTime until) {
		var args = new MapSqlParameterSource("tenant", tenant).addValue("worker", worker)
				.addValue("entry", entry == null ? 0L : entry).addValue("from", from).addValue("until", until);
		return Boolean.TRUE.equals(db.queryForObject("""
				SELECT EXISTS (SELECT 1 FROM mom_mes.mes_labor_entry
				    WHERE tenant_id=:tenant AND worker_id=:worker AND id<>:entry AND del_flag='0'
				      AND status IN ('PENDING','APPROVED','VOID_PENDING')
				      AND labor_start<:until AND labor_end>:from)
				""", args, Boolean.class));
	}

	/** 派工曾保存的最新班组修订。准备开始后原修订受到数据库保护。 */
	public Optional<Crew> crew(long tenant, String factory, long arrangeId) {
		return db.query("""
				SELECT revision,team_id,team_code,team_name,shift_code,worker_codes
				FROM mom_mes.mes_labor_crew_515
				WHERE (tenant_id,factory_code,arrange_id)=(:tenant,:factory,:arrange)
				ORDER BY revision DESC LIMIT 1
				""", scope(tenant, factory).addValue("arrange", arrangeId),
				(rs, row) -> new Crew(rs.getInt("revision"), rs.getString("team_id"), rs.getString("team_code"),
					rs.getString("team_name"), rs.getString("shift_code"), rs.getString("worker_codes"))).stream().findFirst();
	}

	/** 保存本厂已核过成员身份的不可改写班组修订。 */
	public void insertCrew(MesTaskArrangeEntity arrange, int revision, long teamId, String code, String name) {
		int count = db.update("""
				INSERT INTO mom_mes.mes_labor_crew_515
				    (tenant_id,factory_code,arrange_id,revision,team_id,team_code,team_name,shift_code,
				     worksite_code,worker_codes)
				VALUES (:tenant,:factory,:arrange,:revision,:team,:code,:name,:shift,:site,:workers)
				""", scope(arrange.getTenantId(), arrange.getFactoryCode())
					.addValue("arrange", arrange.getId()).addValue("revision", revision)
					.addValue("team", teamId).addValue("code", code).addValue("name", name)
					.addValue("shift", arrange.getShiftCode()).addValue("site", arrange.getActualWorksiteCode())
					.addValue("workers", arrange.getWorkerCode()));
		requireOne(count);
	}

	/** 先读原号，同号同事实回原结果。当前派工状态不影响已受理动作的回读。 */
	public Optional<Original> original(long tenant, String factory, String requestId) {
		return db.query("""
				SELECT request_id,arrange_id,actor_id,action,segment_id,crew_revision,fingerprint
				FROM mom_mes.mes_labor_command_515
				WHERE (tenant_id,factory_code,request_id)=(:tenant,:factory,:request)
				""", scope(tenant, factory).addValue("request", requestId),
				(rs, row) -> new Original(rs.getLong("actor_id"), rs.getString("fingerprint"),
					new Receipt(rs.getString("request_id"), rs.getString("arrange_id"),
						Action.valueOf(rs.getString("action")), rs.getString("segment_id"),
						rs.getObject("crew_revision", Integer.class)))).stream().findFirst();
	}

	/** 原命令和实际准备或班组动作使用同一事务，归属字段由服务端原件确定。 */
	public void insertOriginal(MesTaskArrangeEntity arrange, long actorId, String actorCode, Receipt receipt,
			String fingerprint, String reason) {
		int count = db.update("""
				INSERT INTO mom_mes.mes_labor_command_515
				    (tenant_id,factory_code,request_id,arrange_id,actor_id,actor_code,action,
				     fingerprint,reason,segment_id,crew_revision)
				VALUES (:tenant,:factory,:request,:arrange,:actor,:worker,:action,
				        :fingerprint,:reason,CAST(:segment AS bigint),:revision)
				""", scope(arrange.getTenantId(), arrange.getFactoryCode()).addValue("request", receipt.requestId())
					.addValue("arrange", arrange.getId()).addValue("actor", actorId).addValue("worker", actorCode)
					.addValue("action", receipt.action().name()).addValue("fingerprint", fingerprint)
					.addValue("reason", reason).addValue("segment", receipt.segmentId())
					.addValue("revision", receipt.crewRevision()));
		requireOne(count);
	}

	/**
	 * 查原派工的个人工时。使用实际申报的冻结来源分类，后来作废或来源失效仍可回看原件。
	 * @param worker 仅限本人时为实名 ID，审核岗位读取完整派工范围
	 */
	public Page<Entry> entries(long tenant, String factory, long arrangeId, Long worker, long page, boolean classified) {
		var args = scope(tenant, factory).addValue("arrange", arrangeId).addValue("offset", (page - 1) * PAGE_SIZE);
		String predicate = ENTRY_SCOPE;
		if (worker != null) {
			predicate += " AND e.worker_id=:worker";
			args.addValue("worker", worker);
		}
		var rows = db.query("""
				SELECT e.id,e.segment_id,%s AS segment_type,
				       e.worker_id,e.worker_code,e.worker_name,e.labor_start,e.labor_end,e.duration_seconds,
				       e.status,e.reason,e.corrected_from_id
				""".formatted(segmentKind(classified)) + predicate + " ORDER BY e.id DESC LIMIT " + PAGE_SIZE + " OFFSET :offset",
				args, (rs, row) -> new Entry(rs.getString("id"), rs.getString("segment_id"), rs.getString("segment_type"),
					rs.getString("worker_id"), rs.getString("worker_code"), rs.getString("worker_name"),
					time(rs, "labor_start"), time(rs, "labor_end"), rs.getInt("duration_seconds"),
					rs.getString("status"), rs.getString("reason"), rs.getString("corrected_from_id")));
		Long total = db.queryForObject("SELECT count(*) " + predicate, args, Long.class);
		return new Page<>(rows, total);
	}

	/** 一个人的已批准或待作废时间只记一份；准备与加工按原证据分类。 */
	public List<Total> totals(long tenant, String factory, long arrangeId, boolean classified) {
		var args = scope(tenant, factory).addValue("arrange", arrangeId);
		return db.query("""
				WITH facts AS (
				    SELECT %s AS segment_type,
				           e.duration_seconds AS seconds,e.status,e.worker_id
				""".formatted(segmentKind(classified)) + ENTRY_SCOPE + """
				      AND e.status IN ('APPROVED','VOID_PENDING','PENDING')
				)
				SELECT segment_type,
				""" + SUMS + " FROM facts GROUP BY segment_type ORDER BY segment_type",
				args, (rs, row) -> new Total(rs.getString("segment_type"), rs.getString("approved"),
					rs.getString("pending"), rs.getString("void_pending"), rs.getInt("approved_workers")));
	}

	/** 历史工时审批只允许 RUN。出现 SETUP 字样也必须有本期受保护的原准备动作才能分类。 */
	private String segmentKind(boolean classified) {
		return classified ? CLASSIFIED_KIND : "'RUN'";
	}

	/** 班组按实际发生的整秒区间和保留的出勤事实核算，并可逐派工查回原个人记录。 */
	public Page<CrewLedgerRow> ledger(long tenant, String factory, long teamId, LocalDateTime from,
			LocalDateTime until, long page) {
		var args = scope(tenant, factory).addValue("team", teamId).addValue("from", from).addValue("until", until)
				.addValue("offset", (page - 1) * PAGE_SIZE);
		String group = " FROM facts GROUP BY arrange_id,arrange_code,task_code,shift_code,team_code,team_name,segment_type";
		var rows = db.query(LEDGER + """
				SELECT arrange_id,arrange_code,task_code,shift_code,team_code,team_name,segment_type,
				""" + SUMS + group + " ORDER BY arrange_id DESC,segment_type LIMIT " + PAGE_SIZE + " OFFSET :offset",
				args, (rs, row) -> new CrewLedgerRow(rs.getString("arrange_id"), rs.getString("arrange_code"),
					rs.getString("task_code"), rs.getString("shift_code"), rs.getString("team_code"),
					rs.getString("team_name"), rs.getString("segment_type"), rs.getString("approved"),
					rs.getString("pending"), rs.getString("void_pending"), rs.getInt("approved_workers")));
		Long total = db.queryForObject(LEDGER + "SELECT count(*) FROM (SELECT arrange_id" + group + ") AS grouped",
				args, Long.class);
		return new Page<>(rows, total);
	}

	private boolean procedureExists(String signature) {
		return Boolean.TRUE.equals(db.queryForObject("SELECT to_regprocedure(:signature) IS NOT NULL",
				new MapSqlParameterSource("signature", signature), Boolean.class));
	}

	private MapSqlParameterSource scope(long tenant, String factory) {
		return new MapSqlParameterSource("tenant", tenant).addValue("factory", factory);
	}

	private String time(ResultSet row, String field) throws SQLException {
		return row.getObject(field, LocalDateTime.class).toString();
	}

	private void requireOne(int count) {
		if (count != 1) {
			throw new IllegalStateException("实际班组工时原件未完整保存");
		}
	}

	/** 回读首笔实际动作；原号必须和指定办理人、正文及派工匹配。 */
	public record Original(long actorId, String fingerprint, Receipt receipt) {
	}
}
