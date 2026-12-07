package com.kitex.mom.mes.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;

/** 设备生产段模次采集的永久记录。使用实际组织和来源号读取，写入经原生产段与区间守卫校验。 */
@Mapper
public interface MesMoldCycleMapper {

	/** 采集和报工均以这两处守卫存在为前置，避免只安装表就开放设备计量。 */
	@Select("""
			SELECT count(*) = 3 FROM pg_catalog.pg_trigger
			WHERE (tgrelid, tgname) IN (
			    (to_regclass('mom_mes.mes_mold_cycle_513'), 'trg_mes_mold_cycle_513'),
			    (to_regclass('mom_mes.mes_mold_cycle_513'), 'trg_mes_mold_cycle_truncate_513'),
			    (to_regclass('mom_mes.mes_mold_run_507'), 'trg_mes_mold_run_cycle_513')
			) AND tgenabled = 'A'
			""")
	boolean installed();

	/** 同一原设备事件重投时回读首次成功事实，完工后仍可核对。 */
	@Select("""
			SELECT evidence::text FROM mom_mes.mes_mold_cycle_513
			WHERE (tenant_id, factory_code, source_event_id) = (#{tenant}, #{factory}, #{source})
			""")
	String bySource(@Param("tenant") long tenant, @Param("factory") String factory, @Param("source") String source);

	/** 按本厂确切生产段取原计量和冻结依据，用于确认或报工。 */
	@Select("""
			SELECT jsonb_build_object('basis', run_basis, 'evidence', evidence)::text
			FROM mom_mes.mes_mold_cycle_513
			WHERE (tenant_id, factory_code, run_code) = (#{tenant}, #{factory}, #{run})
			""")
	String byRun(@Param("tenant") long tenant, @Param("factory") String factory, @Param("run") String run);

	/** 在锁定的实际派工和同一生产段内登记冻结的计量窗口及原设备观测。 */
	@Insert("""
			INSERT INTO mom_mes.mes_mold_cycle_513 (
			    id, tenant_id, factory_code, arrange_id, source_event_id, run_code, device_code,
			    measured_from, measured_until, cycles, run_basis, evidence
			) VALUES (
			    #{id}, #{tenant}, #{factory}, #{arrange}, #{source}, #{run}, #{device},
			    #{from}, #{until}, #{cycles}, CAST(#{basis} AS jsonb), CAST(#{evidence} AS jsonb)
			)
			""")
	int insert(@Param("id") long id, @Param("tenant") long tenant, @Param("factory") String factory,
			@Param("arrange") long arrange, @Param("source") String source, @Param("run") String run,
			@Param("device") String device, @Param("from") LocalDateTime from, @Param("until") LocalDateTime until,
			@Param("cycles") int cycles, @Param("basis") String basis, @Param("evidence") String evidence);
}
