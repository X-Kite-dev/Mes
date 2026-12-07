package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 逐件返工冲销的原件退回依据与实际入账。
 */
@Mapper
public interface MesPieceReworkReturnMapper {

	/** 分段升级期间保留原报工冲销行为。 */
	@Select("SELECT to_regprocedure('mom_mes.piece_rework_return_context_458(bigint,text,bigint)') IS NOT NULL")
	boolean installed();

	/** 核对完工后回执查询版本，允许 SQL 与服务分段部署。 */
	@Select("SELECT to_regprocedure('mom_mes.piece_rework_completion_evidence_459(bigint,text,bigint)') IS NOT NULL")
	boolean completionEvidenceInstalled();

	/** 读取正式逐件报工的三域原回执。只返回本件，缺证与尚未确认分别保留。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("SELECT mom_mes.piece_rework_completion_evidence_459(#{tenant}, #{factory}, #{report})::text")
	String completionEvidence(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("report") Long report);

	/** 阶段升级期间，未安装撤回账的环境沿用原完工取证。 */
	@Select("SELECT to_regprocedure('mom_mes.piece_rework_recall_evidence_460(bigint,text,bigint)') IS NOT NULL")
	boolean recallEvidenceInstalled();

	/** 显示本件已落账的撤回复检或计划冲减，保留各域原请求与回执。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("SELECT mom_mes.piece_rework_recall_evidence_460(#{tenant}, #{factory}, #{report})::text")
	String recallEvidence(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("report") Long report);

	/** 在原三域回执上补充同事务核准的 MES 实物退件结果。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("SELECT mom_mes.piece_rework_recall_local_evidence_461(#{tenant}, #{factory}, #{report})::text")
	String localRecallEvidence(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("report") Long report);

	/** 兼容先升级服务再安装新版回执查询。 */
	@Select("SELECT to_regprocedure('mom_mes.piece_rework_epoch_evidence_462(bigint,text,bigint)') IS NOT NULL")
	boolean epochEvidenceInstalled();

	/** 当前报工的新完工、独立 QMS 复检及原计划回执。旧报工沿各自历史证据。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("SELECT mom_mes.piece_rework_epoch_evidence_462(#{tenant}, #{factory}, #{report})::text")
	String epochEvidence(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("report") Long report);

	/**
	 * @param requestId 异岗审批的原操作号，同时是 QMS 与 PLAN 撤回号
	 * @param operationFingerprint 异岗批准的完整命令摘要
	 * @param actorId 当时实际批准人的用户主键
	 * @param actorAccount 当时实际批准人的账号
	 * @param canonical 原件复核扫描的规范码
	 * @param reason 当时冻结的批准原因
	 */
	record RecallIntent(String requestId, String operationFingerprint, Long actorId, String actorAccount,
			String canonical, String reason) {
	}

	/** 当前组织原审批的已冻结完工撤回凭证，普通报工纠正返回空。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT request_id, operation_fingerprint, actor_id, actor_account, canonical, reason
			FROM mom_mes.piece_rework_recall_intent_461(#{tenant}, #{factory}, #{approval})
			""")
	RecallIntent recallIntent(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("approval") Long approval);

	/** 标识已具备同事务实际退件能力的数据库版本，分段发布时保留 §460 的审批冻结。 */
	@Select("SELECT to_regprocedure('mom_mes.piece_rework_recall_intent_461(bigint,text,bigint)') IS NOT NULL")
	boolean localRecallInstalled();

	/** 后续完工及复检均接通时，才允许首次提交现场撤回。 */
	@Select("SELECT to_regprocedure('mom_mes.piece_rework_recall_worksite_ready_463()') IS NOT NULL")
	boolean worksiteRecallInstalled();

	/** 核对正式写入与接收所需的数据库保护。 */
	@Select("SELECT mom_mes.piece_rework_recall_worksite_ready_463()")
	boolean worksiteRecallReady();

	/**
	 * @param phase 当前实物的首次撤回资格，READY 或 BLOCKED
	 * @param blocker 原复检、工装、计时或实际库存限制，符合资格时为空
	 */
	record RecallCandidate(String phase, String blocker) {
	}

	/** 取真实待办入口，按原复检、实物、工位可恢复条件筛选。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT phase, blocker
			FROM jsonb_to_record(mom_mes.piece_rework_recall_candidate_463(#{tenant}, #{factory}, #{report}))
				AS candidate(phase text, blocker text)
			""")
	RecallCandidate recallCandidate(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("report") Long report);

	/** 在本地单事务锁定并冻结异岗批准，远程办理必须等待本事务提交。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select(value = """
			SELECT mom_mes.prepare_piece_rework_recall_460(#{tenant}, #{factory}, #{approval}, #{operation},
				#{actor}, #{account}, #{operationFingerprint}, #{evidenceFingerprint}, #{canonical}, #{reason})::text
			""", affectData = true)
	String freezeRecall(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("approval") Long approval,
			@Param("operation") String operation, @Param("actor") Long actor, @Param("account") String account,
			@Param("operationFingerprint") String operationFingerprint, @Param("evidenceFingerprint") String evidenceFingerprint,
			@Param("canonical") String canonical, @Param("reason") String reason);

	/** 只在 QMS 确认实际开检且从未受理撤回时，取同事务结束原申请的凭证。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select(value = """
			SELECT mom_mes.reject_piece_rework_recall_463(#{tenant}, #{factory}, #{approval}, #{operation},
				#{actor}, #{account}, #{fingerprint})
			""", affectData = true)
	String refuseRecall(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("approval") Long approval,
			@Param("operation") String operation, @Param("actor") Long actor, @Param("account") String account,
			@Param("fingerprint") String fingerprint);

	/**
	 * @param canonical 原件内部规范单件码
	 * @param originalStockId 原判退库存行，退回后继续锁定
	 * @param resultStockId 本次待复检的实际产出库存行
	 * @param issueNo 原件的唯一计划来源
	 * @param blocker 当前事实阻止退回的原因，无阻断时为空
	 */
	record Context(String canonical, Long originalStockId, Long resultStockId, String issueNo, String blocker) {
	}

	/** 只返回同组织、同一实际报工对应的逐件返工移交。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT canonical, original_stock_id, result_stock_id, issue_no, blocker
			FROM mom_mes.piece_rework_return_context_458(#{tenant}, #{factory}, #{report})
			""")
	Context context(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("report") Long report);

	/** 用已批准的同一次冲销登记原件实际入库，数据库同时核实对应待判出库。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Insert("""
			INSERT INTO mom_mes.mes_rework_piece_return
				(rework_report_id, tenant_id, factory_code, reverse_request_id, operation_request_id,
					observed_identifier, reviewer_code, inflow_id)
			VALUES (#{report}, #{tenant}, #{factory}, #{approval}, #{operation}, #{identifier}, #{reviewer}, #{inflow})
			""")
	int post(@Param("report") Long report, @Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("approval") Long approval, @Param("operation") String operation, @Param("identifier") String identifier,
			@Param("reviewer") String reviewer, @Param("inflow") Long inflow);
}
