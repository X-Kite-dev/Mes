package com.kitex.mom.mes.mapper;

import com.kitex.mom.mes.dto.MesFeedWithdrawalDTO.Receipt;
import com.kitex.mom.mes.dto.MesFeedWithdrawalDTO.Registration;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/** 撤料申请工作流使用的登记与回读操作。所有读取均以真实租户及实际工厂限定。 */
@Mapper
public interface MesFeedWithdrawalRequestMapper {

	String PROJECTION = """
			SELECT id::text, request_id::text, feed_id::text, outflow_id::text, stock_id::text, source_fingerprint,
			       mat_unit AS unit, quantity::text, source_minimum::text, stock_quantity::text, reason,
			       status, applicant_id::text, create_by, create_time, update_time, review_name, review_note, review_time,
			       inflow_id::text, posted_stock_before::text, posted_stock_after::text
			FROM mom_mes.mes_feed_withdrawal_request AS r
			WHERE tenant_id = #{tenant} AND factory_code = #{factory}
			""";

	/** 将同一提交号的首次登记与重放串行化，避免两个事务分别核对相同的原号。 */
	@Select("SELECT pg_advisory_xact_lock(hashtextextended(#{key}, 0))::text")
	String lockRequest(String key);

	/** 回读同一组织的原请求或其后续取消结果。 */
	@Select(PROJECTION + " AND request_id = CAST(#{requestId} AS uuid)")
	Receipt original(@Param("tenant") long tenant, @Param("factory") String factory, @Param("requestId") String requestId);

	/** 由第425节在落库前锁内核对原行，填写库存、数量及来源快照。 */
	@Insert("""
			INSERT INTO mom_mes.mes_feed_withdrawal_request
			    (id, request_id, tenant_id, factory_code, feed_id, outflow_id, source_fingerprint,
			     quantity, reason, applicant_id, create_by)
			VALUES (#{id}, CAST(#{requestId} AS uuid), #{tenantId}, #{factoryCode}, #{feedId}, #{outflowId}, #{fingerprint},
			        #{quantity}, #{reason}, #{actor}, #{username})
			ON CONFLICT (tenant_id, factory_code, outflow_id) WHERE status = 'PENDING' DO NOTHING
			""")
	int register(Registration registration);

	/** 当前来源全部申请按主键续页，避免较新的申请使下一页错位。 */
	@Select("<script>" + PROJECTION + """
			 AND feed_id = #{feed}
			 <if test="before != null">AND r.id &lt; #{before}</if>
			 <if test="flow != null">AND outflow_id = #{flow}</if>
			 ORDER BY r.id DESC LIMIT 21
			 </script>
			""")
	List<Receipt> history(@Param("tenant") long tenant, @Param("factory") String factory, @Param("feed") long feed,
			@Param("flow") Long flow, @Param("before") Long before);

	/** 待办只展示由其他申请人提交的原单。分页使用稳定主键，状态变化后刷新即可重读。 */
	@Select("<script>" + PROJECTION + """
			 AND status = 'PENDING' AND applicant_id != #{actor}
			 <if test="before != null">AND r.id &lt; #{before}</if>
			 ORDER BY r.id DESC LIMIT 21
			 </script>
			""")
	List<Receipt> pendingReviews(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("actor") long actor, @Param("before") Long before);

	/** 调用原库存恢复及实物复核事务。写函数须清空之前在本会话读到的申请状态。 */
	@Select(value = """
			SELECT mom_mes.mom_review_feed_withdrawal_426(#{tenant},#{factory},#{feed},#{flow},CAST(#{key} AS uuid),
			    #{actor},#{username},#{status},CAST(#{quantity} AS numeric),CAST(#{code} AS text),#{note},#{inflow})
			""", affectData = true)
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	String review(@Param("tenant") long tenant, @Param("factory") String factory, @Param("feed") long feed,
			@Param("flow") long flow, @Param("key") String key, @Param("actor") long actor, @Param("username") String username,
			@Param("status") String status, @Param("quantity") java.math.BigDecimal quantity, @Param("code") String code,
			@Param("note") String note, @Param("inflow") long inflow);

	/** 本人取消仍待复核的原申请；与登记、其他状态变更互斥。 */
	@Update("""
			UPDATE mom_mes.mes_feed_withdrawal_request SET status = 'CANCELLED', cancelled_by_id = #{actor},
			       update_by = #{username}, update_time = localtimestamp
			WHERE tenant_id = #{tenant} AND factory_code = #{factory} AND request_id = CAST(#{requestId} AS uuid)
			  AND feed_id = #{feed} AND outflow_id = #{flow} AND applicant_id = #{actor} AND status = 'PENDING'
			""")
	int cancel(@Param("tenant") long tenant, @Param("factory") String factory, @Param("feed") long feed,
			@Param("flow") long flow, @Param("requestId") String requestId, @Param("actor") long actor,
			@Param("username") String username);
}
