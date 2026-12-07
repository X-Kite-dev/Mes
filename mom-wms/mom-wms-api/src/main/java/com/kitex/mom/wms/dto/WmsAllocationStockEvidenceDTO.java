package com.kitex.mom.wms.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.List;

/** 普通跨仓调拨原单的本仓入账凭证，只承载实际记账结果。 */
public final class WmsAllocationStockEvidenceDTO {

	private WmsAllocationStockEvidenceDTO() {
	}

	/**
	 * @param billId 调拨原单主键，保留长整数原文
	 * @param billNo 调拨原单号
	 * @param warehouseCode 本次实际授权且与调拨原单关联的仓库
	 * @param nextAfterFlowId 有续页时为本页最后一笔流水主键，最后一页为空
	 * @param records 按主键排序的本仓实际入账凭证
	 */
	@Schema(description = "普通调拨本仓入账凭证分页")
	public record Page(String billId, String billNo, String warehouseCode, String nextAfterFlowId,
	                   List<Entry> records) {
	}

	/**
	 * @param flowId 本次实际入库流水主键
	 * @param sourceFlowId 正式原发出或补扣流水主键，无依据时为空
	 * @param targetStockId 本次新生成的库存主键，仅核对过的行提供
	 * @param transferAction 接收、取消退回、批准溢收、超量原路回收或动作未记录的历史入库
	 * @param originStatus 已验证、历史未记录新库存或已有凭证出现缺口
	 * @param materialCode 实际入库物料，历史缺失时为空
	 * @param identifier 实际物料条码或序列号，可为空
	 * @param quantity 实际入账数量，以库存基本单位表示且保留十进制原文，历史缺失时为空
	 * @param unit 实际库存基本单位，历史缺失时为空
	 * @param siteCode 本仓实际入库库位，可为空
	 * @param occurredAt 本次实际入库流水创建时间，可为空
	 */
	@Schema(description = "本仓实际调拨入库流水及新库存来源")
	public record Entry(String flowId, String sourceFlowId, String targetStockId, String transferAction,
	                    String originStatus, String materialCode, String identifier, String quantity,
	                    String unit, String siteCode, LocalDateTime occurredAt) {
	}
}
