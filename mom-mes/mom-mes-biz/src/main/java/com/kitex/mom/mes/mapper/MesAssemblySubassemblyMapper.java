package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 同厂跨工单交接的正式凭证、原生产库存和定向投料。所有入口按已核验的真实组织调用。 */
@Mapper
@InterceptorIgnore(dataPermission = "true", tenantLine = "true")
public interface MesAssemblySubassemblyMapper {

	/** 支持先装第496节时继续查原装配，不将缺迁移误显示为可交接。 */
	@Select("SELECT to_regprocedure('mom_mes.assembly_subassembly_ready_497()') IS NOT NULL")
	Boolean installed();

	/** 核实际半成品、投料、撤料和装配凭证目录。 */
	@Select("SELECT mom_mes.assembly_subassembly_ready_497()")
	Boolean ready();

	/** 按原派工、槽位、父件和实扫子件读取合格的真实库存或已经交接的投料。 */
	@Select("""
		SELECT mom_mes.assembly_subassembly_candidates_497(#{tenant},#{factory},#{arrange},
		    #{parent},#{slot},#{serial})::text
		""")
	String candidates(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("arrange") long arrange, @Param("parent") String parent, @Param("slot") String slot,
			@Param("serial") String serial);

	/** 判断原号是否已经正式交接完成，只读实际操作人及组织。 */
	@Select("""
		SELECT mom_mes.assembly_subassembly_read_497(#{tenant},#{factory},#{actor},CAST(#{request} AS uuid))::text
		""")
	String receipt(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("actor") long actor, @Param("request") String request);

	/** 精确校验本次原父件、原子件并冻结真实交接意图；已办同号按完整字段回读。 */
	@Select("""
		SELECT mom_mes.assembly_subassembly_begin_497(#{tenant},#{factory},#{actor},#{account},#{operation},
		    CAST(#{request} AS uuid),#{arrange},#{parent},#{action},#{slot},#{stock},#{report},#{birthFlow},
		    #{serial},#{previous},#{reason})::text
		""")
	String begin(@Param("tenant") long tenant, @Param("factory") String factory, @Param("actor") long actor,
			@Param("account") String account, @Param("operation") long operation, @Param("request") String request,
			@Param("arrange") long arrange, @Param("parent") String parent, @Param("action") String action,
			@Param("slot") String slot, @Param("stock") long stock, @Param("report") long report,
			@Param("birthFlow") long birthFlow, @Param("serial") String serial,
			@Param("previous") Long previous, @Param("reason") String reason);

	/** 用独立质量放行回执冻结拆下旧件的交接来源，校验原库存入流及真实目标槽位。 */
	@Select("""
		SELECT mom_mes.assembly_handover_begin_503(#{tenant},#{factory},#{actor},#{account},#{operation},
		    CAST(#{request} AS uuid),#{arrange},#{parent},#{action},#{slot},#{stock},NULL,#{releaseReceipt},
		    #{birthFlow},#{serial},#{previous},#{reason})::text
		""")
	String beginRecoveredComponent(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("actor") long actor, @Param("account") String account, @Param("operation") long operation,
			@Param("request") String request, @Param("arrange") long arrange, @Param("parent") String parent,
			@Param("action") String action, @Param("slot") String slot, @Param("stock") long stock,
			@Param("releaseReceipt") long releaseReceipt, @Param("birthFlow") long birthFlow,
			@Param("serial") String serial, @Param("previous") Long previous, @Param("reason") String reason);

	/** 核对放行旧件供料和原库存整件撤料保护。尚未安装第503节时只开放既有子总成。 */
	@Select("SELECT to_regprocedure('mom_mes.assembly_recovered_component_ready_503()') IS NOT NULL")
	Boolean recoveredComponentInstalled();

	/** 数据库已安装时检查实际功能目录。 */
	@Select("SELECT mom_mes.assembly_recovered_component_ready_503()")
	Boolean recoveredComponentReady();

	/** 同事务核定投料、原出库和目标操作，返回永久原号。 */
	@Select("""
		SELECT mom_mes.assembly_subassembly_finish_497(#{tenant},#{factory},#{actor},
		    #{operation},#{feed},#{outflow})::text
		""")
	String finish(@Param("tenant") long tenant, @Param("factory") String factory, @Param("actor") long actor,
			@Param("operation") long operation, @Param("feed") long feed, @Param("outflow") long outflow);
}
