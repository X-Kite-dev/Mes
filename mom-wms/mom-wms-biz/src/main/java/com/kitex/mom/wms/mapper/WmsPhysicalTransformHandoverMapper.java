package com.kitex.mom.wms.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;

/** 调用转换交仓、实收和红冲的仓库事务函数。 */
@Mapper
public interface WmsPhysicalTransformHandoverMapper {

	/** 安装前探测函数身份，不解析未部署的函数调用。 */
	@Select("SELECT to_regprocedure('mom_wms.physical_transform_handover_ready_469()') IS NOT NULL")
	boolean installed();

	/** 核对专用账及必要保护是否就绪。 */
	@Select("SELECT mom_wms.physical_transform_handover_ready_469()")
	boolean ready();

	/** 实收协议单独探测，不影响尚未部署实收的交仓和作废。 */
	@Select("SELECT to_regprocedure('mom_wms.physical_transform_receipt_ready_470()') IS NOT NULL")
	boolean receiptInstalled();

	/** 实际库存及专用实收守卫均就绪时才允许记账。 */
	@Select("SELECT mom_wms.physical_transform_receipt_ready_470()")
	boolean receiptReady();

	/** 仅探测首笔分次实收预览所需目录，旧库不调用新函数。 */
	@Select("""
			SELECT to_regprocedure('mom_wms.transform_first_split_ready_530()') IS NOT NULL
			    AND to_regprocedure('mom_wms.preview_transform_first_split_530(bigint,text,text,text,numeric)') IS NOT NULL
			""")
	boolean firstSplitPreviewInstalled();

	/** 核首笔分次实收预览依赖的原单保护是否就绪。 */
	@Select("SELECT mom_wms.transform_first_split_ready_530()")
	boolean firstSplitPreviewReady();

	/** 只读本租户、工厂、原号及目标仓的首笔拟收份额。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT mom_wms.preview_transform_first_split_530(#{tenant},#{factory},#{request},#{warehouse},#{quantity})::text
			""")
	String previewFirstSplit(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("request") String request, @Param("warehouse") String warehouse, @Param("quantity") BigDecimal quantity);

	/** 老库只保留原交仓路径。分次实收随实际逐笔红冲能力一起开放。 */
	@Select("SELECT to_regprocedure('mom_wms.transform_split_reverse_ready_532()') IS NOT NULL")
	boolean splitReceiptInstalled();

	/** 由数据库核分次实收、红冲和实际两侧库存保护。 */
	@Select("SELECT mom_wms.transform_split_reverse_ready_532()")
	boolean splitReceiptReady();

	/** 探测逐笔分收流向升级是否已安装，较早版本仍可回读原分收。 */
	@Select("SELECT to_regprocedure('mom_wms.transform_split_lineage_ready_533()') IS NOT NULL")
	boolean splitLineageInstalled();

	/** 复核同仓移动/复位、分收双边过账和查询入口的保护。 */
	@Select("SELECT mom_wms.transform_split_lineage_ready_533()")
	boolean splitLineageReady();

	/** 存量库继续读已有分收，有实际关闭目录时才读取关闭回证。 */
	@Select("SELECT to_regprocedure('mom_wms.transform_split_close_ready_534()') IS NOT NULL")
	boolean splitClosureInstalled();

	/** 原通知及两侧关闭保护均已安装时才开放关单。 */
	@Select("SELECT mom_wms.transform_split_close_ready_534()")
	boolean splitClosureReady();

	/** 仅按本厂、本仓及原通知回读全部红回的核对结果或原关单凭证。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT mom_wms.read_transform_split_close_534(#{tenant}, #{factory}, #{handover}, #{warehouse})::text
			""")
	String readSplitClosure(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("warehouse") String warehouse, @Param("handover") String handover);

	/** 查询本仓同一原通知下本笔分收的原库存流向。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT mom_wms.read_transform_split_lineage_533(#{tenant}, #{factory}, #{warehouse}, #{handover}, #{receipt})::text
			""")
	String readSplitLineage(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("warehouse") String warehouse, @Param("handover") String handover, @Param("receipt") String receipt);

	/** 按正式交仓原号核实际分收与净余额。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT mom_wms.read_transform_split_532(#{tenant},#{factory},#{handover},#{warehouse},#{page},#{size})::text
			""")
	String readSplit(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("handover") String handover,
			@Param("warehouse") String warehouse, @Param("page") int page, @Param("size") int size);

	/** 独立查回本次真实分收原号，不因红冲或新实收改变原确认。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT mom_wms.read_transform_split_receipt_531(#{tenant},#{factory},#{handover},#{warehouse},#{receipt})::text
			""")
	String readSplitReceipt(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("handover") String handover, @Param("warehouse") String warehouse, @Param("receipt") String receipt);

	/** 正式分收用当前余额和原冻结摘要核定本次实物及两侧流水，同号只回原回证。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
	@Select(value = """
			SELECT mom_wms.receive_transform_split_531(#{tenant},#{factory},#{handover},#{warehouse},#{receipt},
			    #{site},#{container},#{identifier},#{quantity},#{expectedBefore},#{originFingerprint},#{actor},#{account},#{id})::text
			""", affectData = true)
	String receiveSplit(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("handover") String handover,
			@Param("warehouse") String warehouse, @Param("receipt") String receipt, @Param("site") String site,
			@Param("container") String container, @Param("identifier") String identifier, @Param("quantity") BigDecimal quantity,
			@Param("expectedBefore") BigDecimal expectedBefore, @Param("originFingerprint") String originFingerprint,
			@Param("actor") Long actor, @Param("account") String account, @Param("id") Long id);

	/** 逐笔冻结原实收的红冲申请，登记本次岗位的永久原号。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
	@Select(value = """
			SELECT mom_wms.request_transform_split_reverse_532(#{tenant},#{factory},#{warehouse},#{handover},
			    #{receipt},#{reversal},#{reason},#{actor},#{account},#{id})::text
			""", affectData = true)
	String requestSplitReversal(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("warehouse") String warehouse, @Param("handover") String handover, @Param("receipt") String receipt,
			@Param("reversal") String reversal, @Param("reason") String reason, @Param("actor") Long actor,
			@Param("account") String account, @Param("id") Long id);

	/** 按实际仓、原交仓和指定红冲申请永久回读。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT mom_wms.read_transform_split_reverse_532(#{tenant},#{factory},#{warehouse},#{handover},#{reversal})::text
			""")
	String readSplitReversal(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("warehouse") String warehouse, @Param("handover") String handover, @Param("reversal") String reversal);

	/** 异岗确认红冲或驳回，申请人可撤回，数据库按原申请序列化。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
	@Select(value = """
			SELECT mom_wms.decide_transform_split_reverse_532(#{tenant},#{factory},#{warehouse},#{handover},
			    #{reversal},#{action},#{reason},#{actor},#{account})::text
			""", affectData = true)
	String decideSplitReversal(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("warehouse") String warehouse, @Param("handover") String handover, @Param("reversal") String reversal,
			@Param("action") String action, @Param("reason") String reason, @Param("actor") Long actor,
			@Param("account") String account);

	/** 多份复位库存共用一个红冲原号。额外的标准明细及流水主键由应用按实际行数生成。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
	@Select(value = """
			SELECT mom_wms.decide_transform_split_reverse_535(#{tenant}, #{factory}, #{warehouse}, #{handover},
			    #{reversal}, #{action}, #{reason}, #{actor}, #{account}, string_to_array(#{detailIds}, ',')::bigint[])::text
			""", affectData = true)
	String decideMultiSplitReversal(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("warehouse") String warehouse, @Param("handover") String handover, @Param("reversal") String reversal,
			@Param("action") String action, @Param("reason") String reason, @Param("actor") Long actor,
			@Param("account") String account, @Param("detailIds") String detailIds);

	/** 红冲独立探测，兼容已部署实收的旧库。 */
	@Select("SELECT to_regprocedure('mom_wms.physical_transform_reverse_ready_471()') IS NOT NULL")
	boolean reversalInstalled();

	/** 双边红冲正式目录与保护完整时才启用红冲。 */
	@Select("SELECT mom_wms.physical_transform_reverse_ready_471()")
	boolean reversalReady();

	/** 可独立部署的仓内复位红冲批量库存合同。 */
	@Select("SELECT to_regprocedure('mom_wms.returned_transform_reversal_ready_479()') IS NOT NULL")
	boolean returnedReversalInstalled();

	/** 独立识别本仓实收流向是否安装，兼容只有实收和红冲的版本。 */
	@Select("SELECT to_regprocedure('mom_wms.physical_transform_lineage_ready_473()') IS NOT NULL")
	boolean lineageInstalled();

	/** 核对原实收流向所需库内移动、出库和质量目录是否就绪。 */
	@Select("SELECT mom_wms.physical_transform_lineage_ready_473()")
	boolean lineageReady();

	/** 让既有 Java 标识正则校验和实收过账读取同一份标识策略。 */
	@Select("SELECT mom_wms.lock_transform_receipt_policy_470()")
	boolean lockReceiptPolicy();

	/** 在实际组织与目标仓范围内读取永久原号结果。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("SELECT mom_wms.read_physical_transform_handover_469(#{tenant},#{factory},#{request},#{warehouse})::text")
	String read(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("request") String request,
			@Param("warehouse") String warehouse);

	/** 原号清单分页和计数在同一领域函数内读取。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("SELECT mom_wms.list_physical_transform_handovers_469(#{tenant},#{factory},#{warehouse},#{page},#{size})::text")
	String page(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("warehouse") String warehouse,
			@Param("page") int page, @Param("size") int size);

	/** 查询已授权组织和原接收仓范围内的实收流向。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT mom_wms.read_physical_transform_lineage_473(#{tenant},#{factory},#{warehouse},#{request})::text
			""")
	String readLineage(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("warehouse") String warehouse,
			@Param("request") String request);

	/** 在相同本仓权限下识别正式复位及其逐份红冲流向。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("SELECT mom_wms.read_physical_transform_lineage_479(#{tenant},#{factory},#{warehouse},#{request})::text")
	String readReturnedLineage(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("warehouse") String warehouse, @Param("request") String request);

	/** 可独立部署的本仓组织调拨流向合同。 */
	@Select("SELECT to_regprocedure('mom_wms.read_physical_transform_org_handoff_474(bigint,text,text,text)') IS NOT NULL")
	boolean organizationTransferInstalled();

	/** 在同一实收快照读取本仓原出发、原退回的正式调拨凭证。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT mom_wms.read_physical_transform_org_handoff_474(#{tenant},#{factory},#{warehouse},#{request})::text
			""")
	String readOrganizationTransfer(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("warehouse") String warehouse, @Param("request") String request);

	/** 普通调拨关联独立部署，旧环境保留原实收流向。 */
	@Select("""
			SELECT to_regprocedure('mom_wms.read_physical_transform_allocation_476(bigint,text,text,text,boolean,boolean)')
			       IS NOT NULL
			""")
	boolean ordinaryAllocationInstalled();

	/** 出入侧按服务端所核权限在 SQL 内过滤后汇总，保留本仓证据缺口。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT mom_wms.read_physical_transform_allocation_476(
			    #{tenant},#{factory},#{warehouse},#{request},#{sourceSide},#{targetSide})::text
			""")
	String readOrdinaryAllocation(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("warehouse") String warehouse, @Param("request") String request,
			@Param("sourceSide") boolean sourceSide, @Param("targetSide") boolean targetSide);

	/** 真仓管受理由数据库同号串行，返回本次专用凭证或既有永久回执。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
	@Select(value = """
			SELECT mom_wms.accept_physical_transform_handover_469(
			    #{tenant}, #{factory}, #{request}, #{warehouse}, #{actor}, #{account})::text
			""", affectData = true)
	String accept(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("request") String request,
			@Param("warehouse") String warehouse, @Param("actor") Long actor, @Param("account") String account);

	/** 按原受理凭证登记未收作废，原因及办理人在同一事务固定。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
	@Select(value = """
			SELECT mom_wms.cancel_physical_transform_handover_469(
			    #{tenant}, #{factory}, #{request}, #{warehouse}, #{actor}, #{account}, #{reason})::text
			""", affectData = true)
	String cancel(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("request") String request,
			@Param("warehouse") String warehouse, @Param("actor") Long actor, @Param("account") String account,
			@Param("reason") String reason);

	/** 同一数据库语句完成实际过账和永久回证，共享执行原号及仓库锁。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
	@Select(value = """
			SELECT mom_wms.receive_physical_transform_handover_470(#{tenant},#{factory},#{request},#{warehouse},#{site},
			    #{identifier},#{container,jdbcType=VARCHAR},#{actor},#{account},#{receipt},#{serial})::text
			""", affectData = true)
	String receive(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("request") String request,
			@Param("warehouse") String warehouse, @Param("site") String site, @Param("identifier") String identifier,
			@Param("container") String container, @Param("actor") Long actor, @Param("account") String account,
			@Param("receipt") Long receipt, @Param("serial") boolean serial);

	/** 用原交仓和红冲双原号限定本仓的处理凭证。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT mom_wms.read_physical_transform_reverse_471(
			    #{tenant},#{factory},#{warehouse},#{handover},#{request})::text
			""")
	String readReversal(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("warehouse") String warehouse,
			@Param("handover") String handover, @Param("request") String request);

	/** 按原号冻结实收双方证据，数据库区分新增与幂等回读。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
	@Select(value = """
			SELECT mom_wms.request_physical_transform_reverse_471(
			    #{tenant},#{factory},#{warehouse},#{handover},#{request},#{reason},#{actor},#{account},#{id})::text
			""", affectData = true)
	String requestReversal(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("warehouse") String warehouse,
			@Param("handover") String handover, @Param("request") String request, @Param("reason") String reason,
			@Param("actor") Long actor, @Param("account") String account, @Param("id") Long id);

	/** 异岗批准、驳回或原申请人撤回，批准时同一事务双边过账。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
	@Select(value = """
			SELECT mom_wms.decide_physical_transform_reverse_471(
			    #{tenant},#{factory},#{warehouse},#{handover},#{request},#{action},#{reason},#{actor},#{account})::text
			""", affectData = true)
	String decideReversal(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("warehouse") String warehouse,
			@Param("handover") String handover, @Param("request") String request, @Param("action") String action,
			@Param("reason") String reason, @Param("actor") Long actor, @Param("account") String account);

	/** 复位后沿冻结原号审批。新增雪花 ID 由服务端按实际库存行数分配。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
	@Select(value = """
			SELECT mom_wms.decide_returned_transform_reverse_479(
			    #{tenant},#{factory},#{warehouse},#{handover},#{request},#{action},#{reason},#{actor},#{account},
			    CAST(#{detailIds} AS bigint[]))::text
			""", affectData = true)
	String decideReturnedReversal(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("warehouse") String warehouse, @Param("handover") String handover, @Param("request") String request,
			@Param("action") String action, @Param("reason") String reason, @Param("actor") Long actor,
			@Param("account") String account, @Param("detailIds") String detailIds);
}
