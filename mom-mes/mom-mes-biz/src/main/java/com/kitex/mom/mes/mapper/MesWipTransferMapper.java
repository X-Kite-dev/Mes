package com.kitex.mom.mes.mapper;

import com.kitex.common.data.datascope.MomBaseMapper;
import com.kitex.mom.mes.entity.MesWipTransferEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 在制转运单、原请求锁以及委外衔接单件的实收证明。 */
@Mapper
public interface MesWipTransferMapper extends MomBaseMapper<MesWipTransferEntity> {
    @Select("SELECT pg_advisory_xact_lock(hashtextextended(#{key}, 0))")
    void lockRequest(@Param("key") String key);

	/** 累计升级未安装时，旧转运按原合同办理。 */
	@Select("""
			SELECT pg_catalog.to_regprocedure(
				'mom_mes.outsource_local_serial_origin_523(bigint,text,bigint)') IS NOT NULL
			""")
	Boolean localSerialOriginInstalled();

	/** 只按同租户、实际工厂和精确库存行查询已证明的原生单件；普通库存返回空。 */
	@Select("SELECT mom_mes.outsource_local_serial_origin_523(#{tenant}, #{factory}, #{stockId})")
	String localSerialOrigin(
			@Param("tenant") Long tenant,
			@Param("factory") String factory,
			@Param("stockId") Long stockId);

	/** 与原委外保管、后继报工和库存出生共用完整规范码事务锁。 */
	@Select("SELECT mom_mes.lock_outsource_local_serial_523(#{tenant}, #{factory}, #{serial})")
	void lockLocalSerial(
			@Param("tenant") Long tenant,
			@Param("factory") String factory,
			@Param("serial") String serial);

	/** 按原报工和规范码检查仍占用该件的有效待装或封箱成员。 */
	@Select("""
			SELECT EXISTS (
				SELECT 1
				FROM mom_mes.mes_wrap_record w
				WHERE w.tenant_id = #{tenant} AND w.factory_code = #{factory}
				  AND w.report_id = #{reportId} AND w.transfer_code = #{serial}
				  AND w.del_flag = '0' AND w.quantity > 0
				  AND w.packing_status IN ('STAGED', 'PACKED')
			)
			""")
	boolean hasActivePackageMembership(
			@Param("tenant") Long tenant,
			@Param("factory") String factory,
			@Param("reportId") Long reportId,
			@Param("serial") String serial);

	/** 在实收写入前占用精确新库存和操作ID，提交时由数据库同事务核验两条原生记录。 */
	@Select("""
			SELECT mom_mes.prepare_outsource_local_serial_receive_523(
				#{tenant}, #{factory}, #{transferId}, #{stockId}, #{operationId}, #{action})
			""")
	Boolean prepareLocalSerialReceive(
			@Param("tenant") Long tenant,
			@Param("factory") String factory,
			@Param("transferId") Long transferId,
			@Param("stockId") Long stockId,
			@Param("operationId") Long operationId,
			@Param("action") String action);
}
