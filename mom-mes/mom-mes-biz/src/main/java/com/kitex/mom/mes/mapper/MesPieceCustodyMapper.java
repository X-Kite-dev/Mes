package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.mom.mes.dto.MesPieceCustody;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** MES 保管凭证。所有操作使用同一厂、同一实物与同一份质量申请。 */
@Mapper
@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
public interface MesPieceCustodyMapper {

	/** 未安装时可给出业务提示，避免直接访问缺失的表。 */
	@Select("SELECT to_regprocedure('mom_mes.rework_piece_custody_ready_453()') IS NOT NULL")
	boolean installed();

	/** 原申请状态的外键和两类余额保护同时有效，才可办理新的保管动作。 */
	@Select("SELECT mom_mes.rework_piece_custody_ready_453()")
	boolean ready();

	/** 即使原库存随后变化，仍能按原号读取接件及退回人。 */
	@Select("""
			SELECT application_id::text, request_id, tenant_id::text, factory_code, canonical, report_id::text,
			       stock_id::text, issue_no, receiver_id::text, received_at, returned_by::text, returned_at
			FROM mom_mes.mes_rework_piece_custody
			WHERE application_id=#{key.applicationId} AND request_id=#{key.requestId}
			  AND tenant_id=#{key.tenantId} AND factory_code=#{key.factoryCode} AND canonical=#{key.canonical}
			""")
	MesPieceCustody.Receipt receipt(@Param("key") MesPieceCustody.Key key);

	/** 只有同组织原申请和实际待判余额仍匹配时才能接件。 */
	@Insert("""
			INSERT INTO mom_mes.mes_rework_piece_custody
			    (application_id, request_id, tenant_id, factory_code, canonical, report_id, stock_id, issue_no, receiver_id)
			VALUES (#{key.applicationId}, #{key.requestId}, #{key.tenantId}, #{key.factoryCode}, #{key.canonical},
			        #{report}, #{stock}, #{plan}, #{actor})
			""")
	int receive(@Param("key") MesPieceCustody.Key key, @Param("report") long report, @Param("stock") long stock,
			@Param("plan") String plan, @Param("actor") long actor);

	/** 只结束当前申请的保管，保留原库存、数量、接件人员与时间。 */
	@Update("""
			UPDATE mom_mes.mes_rework_piece_custody SET returned_by=#{actor}, returned_at=clock_timestamp()
			WHERE application_id=#{key.applicationId} AND request_id=#{key.requestId} AND canonical=#{key.canonical}
			  AND tenant_id=#{key.tenantId} AND factory_code=#{key.factoryCode} AND returned_at IS NULL
			""")
	int giveBack(@Param("key") MesPieceCustody.Key key, @Param("actor") long actor);
}
