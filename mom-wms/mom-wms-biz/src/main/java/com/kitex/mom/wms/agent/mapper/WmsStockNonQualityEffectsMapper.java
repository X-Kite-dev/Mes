package com.kitex.mom.wms.agent.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.mom.wms.agent.model.WmsStockNonQualityEffects.Query;
import com.kitex.mom.wms.agent.service.WmsAgentFactoryAccessService.Scope;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** 在已获授权的实际组织和仓内读取原库存、普通调拨及盘点损益的现有凭证。 */
@Mapper
public interface WmsStockNonQualityEffectsMapper {

	/** 原库存的身份、库存单位实存及软归档标记，允许读取非活动原行。 */
	record Stock(String site, String material, String batch, String unit, BigDecimal qty, String deleted) {
	}

	/** 精确库存键命中的调拨流水和同侧原单，无有效原单时单头字段为空。 */
	record AllocationFlow(Long flowId, Long billId, String billNo, String sourceWarehouse, String targetWarehouse,
	                      String allocationState, Boolean sourceDeducted, LocalDateTime issueTime, String direction,
	                      String action, Long sourceStockId, Long targetStockId, Long sourceFlowId, String site,
	                      String material, String batch, String unit, BigDecimal qty, LocalDateTime occurredAt,
	                      String deleted, boolean duplicateIssue) {
	}

	/**
	 * @param warehouse 已授权的实际收退入账仓
	 * @param billId 已核原库存归属的正式调拨单主键
	 * @param sourceFlowId 核对某笔出库份额的收退凭证时提供原发出流水
	 * @param inboundFlowId 核对原库存本身的出生凭证时提供该笔入库流水
	 */
	record ReceiptLookup(String warehouse, Long billId, Long sourceFlowId, Long inboundFlowId) {
	}

	/** 正式收退入流及第475节核过的库存出生键。原流、目标或完整数量证据未核时对应字段为空。 */
	record AllocationReceipt(Long flowId, Long billId, Long sourceFlowId, String warehouse, String site,
	                         String action, String material, String batch, String unit, BigDecimal qty,
	                         LocalDateTime occurredAt, Long provedSourceFlowId, Long provedStockId,
	                         String originStatus, BigDecimal currentQty, String deleted) {
	}

	/** 盘点原计划、盘点明细、实际出入库单据及精确库存流水对应的调账候选。 */
	record CountFlow(Long flowId, Long planId, String planNo, Long lineId, Long billId, String billNo,
	                 Long billLineId, String site, String material, String batch, String unit, BigDecimal qty,
	                 LocalDateTime occurredAt, boolean formallyPosted) {
	}

	/** 使用服务已验证的租户、实际工厂与实际仓的三项显式边界核对原库存。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	Stock stock(@Param("scope") Scope scope, @Param("query") Query query);

	/** 检查第475节读取入口和当前数据库角色的查询权限。 */
	boolean canReadAllocationReceipts();

	/** 检查原盘点差异审批表是否可供当前角色核实实际调账状态。 */
	boolean canReadCountApprovals();

	/**
	 * 按原仓授权侧查询调查后精确命中原库存键的调拨记录、时间缺失候选及可能已有后续收退的原发出。
	 * 无库存主键的旧业务单由岗位沿原单人工核对。
	 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	List<AllocationFlow> allocationFlows(@Param("scope") Scope scope, @Param("query") Query query,
	                                     @Param("outbound") boolean outbound, @Param("inbound") boolean inbound,
	                                     @Param("since") LocalDateTime since, @Param("limit") int limit);

	/**
	 * 从已按实际仓验权的原单、发出或入流主键读取对应入流；目标库存只使用第475节核实的出生身份。
	 * 调用方不得传空集合，也不得使用入参提供的任意流水主键。
	 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	List<AllocationReceipt> allocationReceipts(@Param("scope") Scope scope,
	                                           @Param("lookups") List<ReceiptLookup> lookups,
	                                           @Param("limit") int limit);

	/**
	 * 按同一原仓精确库存行读取盘盈或盘亏，使用已过账计划、审批、正式单据和实际库存流水共同取证。
	 * 任何原件不闭合的候选状态保持待核，不提供方向数量。
	 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	List<CountFlow> countFlows(@Param("scope") Scope scope, @Param("query") Query query,
	                           @Param("outbound") boolean outbound, @Param("since") LocalDateTime since,
	                           @Param("limit") int limit);
}
