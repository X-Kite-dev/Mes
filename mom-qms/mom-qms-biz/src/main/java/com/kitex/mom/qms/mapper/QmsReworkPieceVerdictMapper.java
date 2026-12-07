package com.kitex.mom.qms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.mom.qms.dto.QmsReworkPieceApplicationDTO;
import com.kitex.mom.qms.dto.QmsReworkPieceVerdict;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 单件返工签发凭证，来源身份和判退原因统一引用不可变的原申请。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface QmsReworkPieceVerdictMapper {

	/** 旧环境可继续办理接件与退回。签发前须安装第 454 节。 */
	@Select("SELECT to_regprocedure('mom_qms.rework_piece_verdict_ready_454()') IS NOT NULL")
	boolean installed();

	/** 确认接件外键、签发履历及计划来源保护均已生效。 */
	@Select("SELECT mom_qms.rework_piece_verdict_ready_454()")
	boolean ready();

	/** 只按已授权原申请读回签发原件，不依赖远端在线或当前计划版本。 */
	@Select("""
			SELECT r.id::text AS application_id, r.request_id, r.tenant_id::text, r.factory_code,
			       r.task_id::text, r.piece_id::text, r.canonical, r.report_id::text, r.stock_id::text,
			       r.issue_no, r.reason, v.signed_by::text, v.signed_at, v.revoked_by::text, v.revoked_at, v.revoke_reason
			FROM mom_qms.qms_rework_piece_verdict v JOIN mom_qms.qms_rework_piece_request r ON r.id=v.application_id
			WHERE r.id=CAST(#{r.id} AS bigint) AND r.tenant_id=CAST(#{r.tenantId} AS bigint)
			  AND r.factory_code=#{r.factoryCode} AND r.request_id=#{r.requestId}
			""")
	QmsReworkPieceVerdict.Receipt receipt(@Param("r") QmsReworkPieceApplicationDTO.Receipt application);

	/** 同一原任务锁内签发，复合外键仅接受仍在保管的原件。 */
	@Insert("""
			INSERT INTO mom_qms.qms_rework_piece_verdict(application_id, signed_by)
			SELECT id, #{actor} FROM mom_qms.qms_rework_piece_request
			WHERE id=CAST(#{r.id} AS bigint) AND tenant_id=CAST(#{r.tenantId} AS bigint)
			  AND factory_code=#{r.factoryCode} AND request_id=#{r.requestId} AND status='REQUESTED'
			""")
	int sign(@Param("r") QmsReworkPieceApplicationDTO.Receipt application, @Param("actor") long actor);

	/** 只撤有效指令，保留原签发人和时间。退回实物仍由车间办理。 */
	@Update("""
			UPDATE mom_qms.qms_rework_piece_verdict v SET revoked_by=#{actor}, revoked_at=clock_timestamp(), revoke_reason=#{reason}
			FROM mom_qms.qms_rework_piece_request r
			WHERE v.application_id=r.id AND r.id=CAST(#{r.id} AS bigint) AND r.tenant_id=CAST(#{r.tenantId} AS bigint)
			  AND r.factory_code=#{r.factoryCode} AND r.request_id=#{r.requestId} AND v.revoked_at IS NULL
			""")
	int revoke(@Param("r") QmsReworkPieceApplicationDTO.Receipt application,
			@Param("actor") long actor, @Param("reason") String reason);
}
