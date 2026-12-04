package com.kitex.mom.wms.service.bill;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.api.feign.RemoteMesNoticePlanSharesService;
import com.kitex.mom.mes.dto.MesNoticePlanShares;
import com.kitex.mom.wms.service.WmsMobileInboundReceiptService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

/** 为当前岗位定位一张明确授权的仓库通知，凭原申请读取 MES 分摊。查询独立于扫码、建单和过账。 */
@Service
@RequiredArgsConstructor
public class WmsNoticePlanSharesService {

	private final WmsInBillAccess access;
	private final WmsMobileInboundReceiptService mobile;
	private final NamedParameterJdbcTemplate db;
	private final RemoteMesNoticePlanSharesService mes;

	/** 计划和仓储 Web 共用原工单收货查询的工厂与原仓查看权限。 */
	public MesNoticePlanShares.View web(Long notice, Long task) {
		var scope = access.receiptReadScope();
		return read(origin(scope.tenant(), scope.factory(), notice, task,
				warehouse -> !access.readableProductWarehouses(scope, List.of(warehouse)).isEmpty()));
	}

	/** PDA 在扫码读取原通知后使用相同的移动收货业务类型与仓库权限。 */
	public MesNoticePlanShares.View mobile(Long notice, Long task) {
		var header = mobile.authorizedSource(notice);
		return read(origin(header.getTenantId(), header.getFactoryCode(), notice, task,
				warehouse -> Objects.equals(header.getWarehouseCode(), warehouse)));
	}

	/** 指纹、数量及原号均取自组织内的真实通知，不使用终端上送值。旧、新协议若出现同号则拒绝归属。 */
	private MesNoticePlanShares.Origin origin(Long tenant, String factory, Long notice, Long task,
			Predicate<String> visible) {
		var params = new MapSqlParameterSource("tenant", tenant).addValue("factory", factory)
				.addValue("notice", notice).addValue("task", task);
		String scope = """
				FROM mom_wms.wms_in_notice n
				WHERE n.tenant_id=:tenant AND n.factory_code=:factory AND n.document_id=:task
				  AND n.document_table='mes_task' AND n.bill_type='product' AND n.del_flag='0'
				""";
		var rows = db.query("""
				SELECT n.warehouse_code,n.source_request_id,n.notice_in_num,
				       coalesce(n.mes_request_fingerprint,n.source_request_fingerprint) AS fingerprint
				""" + scope + " AND n.id=:notice", params, (row, index) -> new MesNoticePlanShares.Origin(
				tenant, factory, notice, task, row.getString("warehouse_code"),
				WmsReceiptReportSources.requestId(row.getString("source_request_id")), row.getString("fingerprint"),
				row.getBigDecimal("notice_in_num")));
		if (rows.size() != 1 || rows.get(0).warehouseCode() == null || !visible.test(rows.get(0).warehouseCode())) {
			throw new CheckedException("当前岗位无法查看该工单及仓库通知");
		}
		var origin = rows.get(0);
		if (origin.requestId() == null || origin.fingerprint() == null || !origin.fingerprint().matches("[a-fA-F0-9]{64}")
				|| origin.quantity() == null || origin.quantity().signum() <= 0) {
			throw new CheckedException("原通知的 MES 申请、指纹或数量待核");
		}
		params.addValue("legacy", "MES_TASK_IN_WMS:" + origin.requestId())
				.addValue("current", "MES_TASK_IN_WMS_V2:" + origin.requestId());
		Long count = db.queryForObject("SELECT count(*) " + scope + " AND n.source_request_id IN (:legacy,:current)",
				params, Long.class);
		if (!Long.valueOf(1L).equals(count)) {
			throw new CheckedException("该工单与原入库申请未唯一定位到成品通知");
		}
		return origin;
	}

	private MesNoticePlanShares.View read(MesNoticePlanShares.Origin origin) {
		var response = mes.read(origin);
		if (response == null || !response.isOk() || response.getData() == null) {
			throw new CheckedException(response != null && response.getMsg() != null
					? response.getMsg() : "MES 计划分摊暂未返回");
		}
		var view = response.getData();
		if (!view.matches(origin)) {
			throw new CheckedException("MES 返回的计划分摊与当前通知不一致");
		}
		return view;
	}
}
