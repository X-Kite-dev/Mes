package com.kitex.mom.qms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.mom.qms.dto.QmsPieceReworkApproval.Candidate;
import com.kitex.mom.qms.dto.QmsPieceReworkApproval.Entry;
import com.kitex.mom.qms.dto.QmsPieceReworkApproval.Policy;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 工厂审批规则和工序不合格品单的原件关联。查询均携带实际租户和工厂。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface QmsPieceReworkApprovalMapper {

	/** 兼容按章节实施的库。 */
	@Select("SELECT to_regprocedure('mom_qms.piece_rework_approval_ready_456()') IS NOT NULL")
	boolean installed();

	/** 枚举实际工厂的已设置规则，包括改回 MRB 的工序，避免配置覆盖旧版本。 */
	@Select("""
			SELECT DISTINCT ON (process_code) process_code, quality_direct, revision::text,
			       changed_by, changed_at::text
			FROM mom_qms.qms_piece_rework_policy
			WHERE tenant_id=#{tenant} AND factory_code=#{factory}
			ORDER BY process_code, revision DESC
			""")
	List<Policy> policies(@Param("tenant") long tenant, @Param("factory") String factory);

	/** 同一组织工序下对版本实施比较和写入，重复提交原版本及相同值返回已生效记录。 */
	@Select(value = """
			SELECT process_code, quality_direct, revision::text, changed_by, changed_at::text
			FROM mom_qms.save_piece_rework_policy_456(
			    #{tenant}, #{factory}, #{process}, #{direct}, #{revision}, #{actor})
			""", affectData = true)
	Policy save(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("process") String process, @Param("direct") boolean direct,
			@Param("revision") long revision, @Param("actor") String actor);

	/** 实际工序全检产出的不合格品单改由 MES 原件保全。 */
	@Select("SELECT mom_qms.is_piece_rework_case_456(#{tenant},#{factory},#{task},#{quantity})")
	boolean procedureCase(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("task") long task, @Param("quantity") java.math.BigDecimal quantity);

	/** 返回已向 MES 核过库存且可以单独进入 MRB 的实物，按原 NCR 组织隔离。 */
	@Select("""
			SELECT piece_id::text,canonical,report_id::text,issue_no,reason
			FROM mom_qms.piece_mrb_candidates_456(#{tenant},#{factory},#{ncr})
			""")
	List<Candidate> candidates(@Param("tenant") long tenant, @Param("factory") String factory, @Param("ncr") long ncr);

	/** 直接签发保留一件未分类余额，正式登记后由实际不合格明细占用。 */
	@Select("SELECT mom_qms.reserved_piece_rework_456(#{ncr})")
	int reserved(@Param("ncr") long ncr);

	/** 进入签发前展示本厂原样本当前的审批途径。写入仍由数据库在原锁内重新检查。 */
	@Select("SELECT mode,ncr_no FROM mom_qms.piece_rework_entry_456(#{tenant},#{factory},#{task},#{piece},#{request})")
	Entry entry(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long task,
			@Param("piece") long piece, @Param("request") String request);

	/** 只有实际返工单的原规范码复检合格且 MES 接收结果后才具备独立关闭资格。 */
	default boolean passed(long tenant, String factory, long detail) {
		return passedInitial(tenant, factory, detail)
				|| epochQualificationInstalled() && passedEpoch(tenant, factory, detail);
	}

	@Select("SELECT mom_qms.piece_rework_passed_456(#{tenant},#{factory},#{detail})")
	boolean passedInitial(@Param("tenant") long tenant, @Param("factory") String factory, @Param("detail") long detail);

	@Select("SELECT to_regprocedure('mom_qms.piece_rework_epoch_passed_461(bigint,text,bigint)') IS NOT NULL")
	boolean epochQualificationInstalled();

	@Select("SELECT mom_qms.piece_rework_epoch_passed_461(#{tenant},#{factory},#{detail})")
	boolean passedEpoch(@Param("tenant") long tenant, @Param("factory") String factory, @Param("detail") long detail);
}
