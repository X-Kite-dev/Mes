package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.entity.MesMaterialReceiptEntity;
import com.kitex.mom.mes.entity.MesWarehouseLiveStockEntity;

import java.math.BigDecimal;
import java.util.Objects;

/** 投料和退库共用的原签收单件判定。调用方先按库存所属组织读取原 RECEIVE。 */
final class MesIssuedPieceEvidence {
	private MesIssuedPieceEvidence() {
	}

	/** 有签收主键时必须取得原件；历史快照缺单件标记时沿用普通计量。 */
	static boolean wholePiece(MesWarehouseLiveStockEntity stock, MesMaterialReceiptEntity receipt) {
		if (receipt == null || !JSONUtil.isTypeJSONObject(receipt.getSourceSnapshot())) {
			throw new CheckedException("线边库存 " + stock.getId() + " 的原签收快照缺失，请核对收料记录");
		}
		var snapshot = JSONUtil.parseObj(receipt.getSourceSnapshot());
		Object serial = snapshot.get("issuedAsSerial");
		if (serial == null || Boolean.FALSE.equals(serial)) {
			return false;
		}
		if (!Boolean.TRUE.equals(serial) || receipt.getNoticeId() == null || receipt.getWmsOutDetailId() == null
				|| !receipt.getNoticeId().toString().equals(snapshot.getStr("id"))
				|| !receipt.getWmsOutDetailId().toString().equals(snapshot.getStr("wmsOutDetailId"))
				|| !Objects.equals(snapshot.getStr("matCode"), stock.getMatCode())
				|| !Objects.equals(snapshot.getStr("matUnit"), stock.getMatUnit())
				|| !Objects.equals(snapshot.getStr("matBatch"), stock.getMatBatch())
				|| StrUtil.isBlank(stock.getMatBarcode()) || !stock.getMatBarcode().equals(snapshot.getStr("matBarcode"))
				|| stock.getNum() == null || stock.getNum().compareTo(BigDecimal.ONE) != 0) {
			throw new CheckedException("出库单件与原签收实物不一致或数量被拆分，请核对原序列号");
		}
		return true;
	}
}
