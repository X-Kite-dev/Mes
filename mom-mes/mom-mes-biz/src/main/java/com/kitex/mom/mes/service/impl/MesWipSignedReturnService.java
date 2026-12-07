package com.kitex.mom.mes.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mdm.entity.MdmWarehouseLocationEntity;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.entity.MesWipTransferEntity;
import com.kitex.mom.mes.mapper.MesWipSignedReturnMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Objects;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/** 已签收的委外接续实物另开原生退回单，冻结原签收与库位身份。 */
@Component
@RequiredArgsConstructor
public class MesWipSignedReturnService {

	private final MesWipSignedReturnMapper store;
	private final ObjectMapper json;

	/** 原接收件仍在原工位且可退回时给出两个真实库位和该件身份。 */
	Basis basis(long tenant, String factory, Long stock, Long original) {
		return active() ? decode(store.basis(tenant, factory, stock, original)) : null;
	}

	/** 读取新退回单冻结的原正向单和两个实物交接地点。 */
	Basis dispatch(MesWipTransferEntity transfer) {
		return active() ? decode(store.dispatch(transfer.getTenantId(), transfer.getFactoryCode(), transfer.getId())) : null;
	}

	/** 库位编码和主键均沿原收发快照核对，排除重建同码或跨仓换位。 */
	void checkLocations(Basis basis, MdmWarehouseLocationEntity from, MdmWarehouseLocationEntity to) {
		require(basis.fromLocationCode().equals(from.getLocationCode()) && basis.toLocationCode().equals(to.getLocationCode())
				&& basis.fromLocationId().equals(Objects.toString(from.getId(), ""))
				&& basis.toLocationId().equals(Objects.toString(to.getId(), "")),
				"已签收原件须从实际接收位置退回原发出库位");
	}

	/** 保留新生原生发出事件和旧签收的关系，失败整笔回滚。 */
	void register(MesWipTransferEntity transfer, Basis basis) {
		require(store.register(transfer.getTenantId(), transfer.getFactoryCode(), transfer.getId(),
				Long.parseLong(basis.originalTransferId())), "已签收原件退回未取得原发出与签收依据");
	}

	/** 正常报工沿既有冲销入口。已物理退回的报工只准扣本件实际新签收库存。 */
	Long returnedStock(MesTaskReportEntity report) {
		return active() ? store.returnedStock(report.getTenantId(), report.getFactoryCode(), report.getId()) : null;
	}

	/** 原实物仍在下游时，冲销预览指明先在原路签回，同一审批继续重核。 */
	boolean returnPending(MesTaskReportEntity report) {
		return active() && store.returnPending(report.getTenantId(), report.getFactoryCode(), report.getId());
	}

	private boolean active() {
		if (!store.installed()) {
			return false;
		}
		require(store.ready(), "签收后退回保护目录不完整，请核对当前数据库版本");
		return true;
	}

	private Basis decode(String value) {
		if (value == null) {
			return null;
		}
		try {
			return json.readValue(value, Basis.class);
		}
		catch (JsonProcessingException exception) {
			throw new CheckedException("已签收退回的原实物依据不完整", exception);
		}
	}

	/**
	 * @param originalTransferId 已结清的原正向转运号
	 * @param receiptId 同一原件的正向独立实收回执主键
	 * @param stockId 原正向实收实际形成的库存行
	 * @param sourceReportId 原工序的实际良品报工 ID
	 * @param canonical 该件原规范标识
	 * @param fromLocationCode 退回发出位置，取原正向接收点
	 * @param toLocationCode 退回接收位置，取原正向发出点
	 * @param fromLocationId 退回发出处原实际库位主键
	 * @param toLocationId 退回接收处原实际库位主键
	 */
	record Basis(String originalTransferId, String receiptId, String stockId, String sourceReportId, String canonical,
			String fromLocationCode, String toLocationCode, String fromLocationId, String toLocationId) {
	}
}
