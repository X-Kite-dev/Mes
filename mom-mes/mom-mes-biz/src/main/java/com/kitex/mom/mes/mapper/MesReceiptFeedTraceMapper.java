package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.mom.mes.dto.MesReceiptFeedTraceDTO.Movement;
import com.kitex.mom.mes.dto.MesReceiptFeedTraceDTO.Origin;
import com.kitex.mom.mes.dto.MesSubstituteReceiptPage;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 沿原签收、真实接收入库流水及逐来源投料出库核账，保留已归零库存。 */
@Mapper
public interface MesReceiptFeedTraceMapper {

	/** 用通知和原签收双游标翻页，避免同一出库明细分次签收时跳行；已冲销的原签收保留。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT n.id::text AS notice_id, n.wms_out_detail_id::text AS wms_detail_id,
			       n.resource_no AS out_bill, n.bill_no AS picking_bill, n.mat_batch AS batch,
			       n.mat_unit AS unit, n.substitute_ratio::text AS ratio, n.notice_in_num::text AS notified,
			       n.in_num::text AS net_received, r.id::text AS receipt_id, r.quantity::text AS received,
			       EXISTS (SELECT 1 FROM mom_mes.mes_material_receipt v
			               WHERE v.tenant_id=n.tenant_id AND v.factory_code=n.factory_code AND v.notice_id=n.id
			                 AND v.source_receipt_id=r.id AND v.operation_type='REVERSE' AND v.del_flag='0') AS reversed
			FROM mom_mes.mes_warehouse_material_in_bill n
			LEFT JOIN mom_mes.mes_material_receipt r ON r.notice_id=n.id AND r.tenant_id=n.tenant_id
			  AND r.factory_code=n.factory_code AND r.operation_type='RECEIVE' AND r.del_flag='0'
			WHERE n.tenant_id=#{tenant} AND n.factory_code=#{factory} AND n.del_flag='0'
			  AND n.reservation_no=#{reservation} AND n.requirement_mat_code=#{requirement} AND n.mat_code=#{actual}
			  AND (CAST(#{notice} AS bigint) IS NULL
			       OR (n.id, coalesce(r.id, 0)) < (CAST(#{notice} AS bigint), coalesce(CAST(#{receipt} AS bigint), 0)))
			ORDER BY n.id DESC, r.id DESC NULLS LAST LIMIT 21
			""")
	List<MesSubstituteReceiptPage.Line> substituteReceipts(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("reservation") String reservation, @Param("requirement") String requirement, @Param("actual") String actual,
			@Param("notice") Long notice, @Param("receipt") Long receipt);

	/** 在已授权组织内读取本通知的一笔接收。缺原入库或库存时保留空值，重复来源由调用方拒绝。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			SELECT n.id::text AS notice_id, r.id::text AS receipt_id, n.mat_code AS material, n.mat_batch AS batch,
			       n.mat_unit AS unit, r.quantity::text AS received,
			       EXISTS (SELECT 1 FROM mom_mes.mes_material_receipt v
			                WHERE v.tenant_id=r.tenant_id AND v.factory_code=r.factory_code
			                  AND v.source_receipt_id=r.id AND v.notice_id=n.id AND v.operation_type='REVERSE' AND v.del_flag='0') AS reversed,
			       i.source_stock_id::text AS stock_id,
			       CASE WHEN s.del_flag='0' THEN s.num::text WHEN s.del_flag='1' THEN '0' END AS stock_balance
			FROM mom_mes.mes_material_receipt r
			JOIN mom_mes.mes_warehouse_material_in_bill n ON n.id=r.notice_id AND n.tenant_id=r.tenant_id
			  AND n.factory_code=r.factory_code AND n.del_flag='0'
			LEFT JOIN mom_mes.mes_warehouse_inout i ON i.material_receipt_id=r.id AND i.bill_id=n.id
			  AND i.tenant_id=r.tenant_id AND i.factory_code=r.factory_code AND i.del_flag='0'
			  AND i.biz_type='reception' AND i.operate_type='in' AND i.mat_code=n.mat_code AND i.mat_unit=n.mat_unit
			  AND i.operate_num=r.quantity AND i.stock_proof_version='STOCK_LINE_V1'
			LEFT JOIN mom_mes.mes_warehouse_live_stock s ON s.id=i.source_stock_id AND s.tenant_id=r.tenant_id
			  AND s.factory_code=r.factory_code AND s.material_receipt_id=r.id AND s.mat_unit=n.mat_unit
			WHERE r.tenant_id=#{tenant} AND r.factory_code=#{factory} AND r.id=#{receipt}
			  AND r.notice_id=#{notice} AND r.operation_type='RECEIVE' AND r.del_flag='0'
			LIMIT 2
			""")
	List<Origin> origin(@Param("tenant") long tenant, @Param("factory") String factory,
			@Param("notice") long notice, @Param("receipt") long receipt);

	/** 仅按原库存身份追溯；对无逐源凭证的旧出库仍显示原扣量，但不给出源级实耗。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			WITH page AS (
			    SELECT o.* FROM mom_mes.mes_warehouse_inout o
			    WHERE o.tenant_id=#{tenant} AND o.factory_code=#{factory} AND o.source_stock_id=#{stock}
			      AND o.biz_type='feeding' AND o.operate_type='out' AND o.del_flag='0'
			      AND (CAST(#{before} AS bigint) IS NULL OR o.id < #{before})
			    ORDER BY o.id DESC LIMIT 21
			)
			SELECT o.id AS outflow_id, f.id AS feed_id, f.task_code, f.arrange_code, f.mat_code AS material,
			       f.requirement_mat_code AS requirement, f.substitute_flag AS substitute,
			       f.substitute_ratio AS ratio,
			       CASE WHEN o.mat_code=#{material} AND o.mat_unit=#{unit} THEN o.operate_num END AS issued,
			       coalesce(b.id IS NOT NULL AND l.id IS NOT NULL AND o.material_receipt_id=#{receipt}
			           AND o.mat_code=#{material} AND o.mat_unit=#{unit} AND f.mat_code=o.mat_code
			           AND f.mat_unit=o.mat_unit AND b.quantity=f.feed_num AND b.unit=f.mat_unit
			           AND l.quantity=o.operate_num AND l.unit=o.mat_unit AND l.mutation_key=o.stock_out_mutation_key
			           AND l.source_snapshot::jsonb->>'material_receipt_id'=CAST(#{receipt} AS text), false) AS proven,
			       f.feed_num AS feed_quantity, f.used_num AS feed_used,
			       mom_mes.mom_feed_withdrawn_426(o.tenant_id,o.factory_code,f.id) AS posted,
			       mom_mes.mom_feed_withdrawn_426(o.tenant_id,o.factory_code,f.id,o.id) AS source_posted
			FROM page o
			LEFT JOIN mom_mes.mes_warehouse_feed f ON f.id=o.bill_id AND f.arrange_code=o.bill_no
			  AND f.tenant_id=o.tenant_id AND f.factory_code=o.factory_code AND f.del_flag='0'
			LEFT JOIN mom_mes.mes_warehouse_feed_birth b ON b.feed_id=f.id AND b.tenant_id=o.tenant_id
			  AND b.factory_code=o.factory_code AND b.del_flag='0' AND b.status='RECORDED'
			LEFT JOIN mom_mes.mes_warehouse_feed_birth_line l ON l.birth_id=b.id AND l.outflow_id=o.id
			  AND l.stock_id=o.source_stock_id AND l.tenant_id=o.tenant_id AND l.factory_code=o.factory_code AND l.del_flag='0'
			ORDER BY o.id DESC
			""")
	List<Movement> movements(@Param("tenant") long tenant, @Param("factory") String factory, @Param("stock") long stock,
			@Param("receipt") long receipt, @Param("material") String material, @Param("unit") String unit, @Param("before") Long before);
}
