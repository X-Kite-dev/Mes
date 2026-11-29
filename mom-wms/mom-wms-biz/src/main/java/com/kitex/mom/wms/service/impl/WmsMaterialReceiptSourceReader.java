package com.kitex.mom.wms.service.impl;

import cn.hutool.core.util.StrUtil;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.wms.entity.WmsOutBillDetailEntity;
import com.kitex.mom.wms.entity.WmsOutBillEntity;
import com.kitex.mom.wms.entity.WmsOutNoticeEntity;
import com.kitex.mom.wms.enums.OutBillTypeEnum;
import com.kitex.mom.wms.mapper.WmsInoutFlowMapper;
import com.kitex.mom.wms.mapper.WmsOutBillDetailMapper;
import com.kitex.mom.wms.mapper.WmsOutBillMapper;
import com.kitex.mom.wms.mapper.WmsOutNoticeMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;

/** 从同一已提交快照核对生产领料原单和实物流水，供 MES 现场签收使用。 */
@Service
@RequiredArgsConstructor
public class WmsMaterialReceiptSourceReader {

	private final WmsOutBillDetailMapper detailMapper;
	private final WmsOutBillMapper billMapper;
	private final WmsOutNoticeMapper noticeMapper;
	private final WmsInoutFlowMapper flows;

	/** 按实际出库行回读本组织的单头、来源通知和单件标记。已知实物冲突须先核实原单。 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public WmsOutBillEntity source(Long detailId) {
		Long tenant = TenantContextHolder.getTenantId();
		String factory = FactoryContextHolder.getFactoryCode();
		if (tenant == null || tenant <= 0 || StrUtil.isBlank(factory) || detailId == null || detailId <= 0) {
			throw new CheckedException("缺少当前租户、工厂或出库明细");
		}
		WmsOutBillDetailEntity detail = detailMapper.selectById(detailId);
		if (detail == null || !tenant.equals(detail.getTenantId()) || !factory.equals(detail.getFactoryCode())) {
			throw new CheckedException("当前工厂未找到原出库明细");
		}
		WmsOutBillEntity bill = billMapper.selectById(detail.getBillId());
		if (bill == null || !tenant.equals(bill.getTenantId()) || !factory.equals(bill.getFactoryCode())
				|| !Objects.equals(bill.getWarehouseCode(), detail.getWarehouseCode())
				|| !OutBillTypeEnum.PRODUCE_OUT.getCode().equals(bill.getBillType())) {
			throw new CheckedException("原出库明细与生产发料单的组织、仓库或类型不符");
		}
		if (bill.getNoticeId() != null) {
			WmsOutNoticeEntity notice = noticeMapper.selectById(bill.getNoticeId());
			if (notice == null || !tenant.equals(notice.getTenantId()) || !factory.equals(notice.getFactoryCode())) {
				throw new CheckedException("当前工厂未找到原出库通知");
			}
			bill.setDocumentId(notice.getDocumentId());
			bill.setDocumentTable(notice.getDocumentTable());
		}
		String identity = flows.productionIssueIdentity(bill, detail);
		detail.setIssuedAsSerial(switch (identity) {
			case "SERIAL" -> Boolean.TRUE;
			case "BULK" -> Boolean.FALSE;
			case "UNKNOWN" -> null;
			default -> throw new CheckedException("出库明细 " + detailId + " 的批次、条码或数量与实物流水不一致，请核对原出库单");
		});
		bill.setDetails(List.of(detail));
		return bill;
	}
}
