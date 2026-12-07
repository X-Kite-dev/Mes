package com.kitex.mom.wms.agent.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** 备件对单只核仓库正式的其他收发单。原单、明细、库存流水分别查证。 */
@Mapper
public interface WmsRepairVoucherMapper {
    /** 收发单身份、方向和原仓。documentTable/documentId 用于识别已归属于其他来源的单据。 */
    record Bill(Long id, String number, String direction, String warehouse, String state,
                String documentTable, Long documentId, Long noticeId, Long matchedNoticeId,
                String noticeDocumentTable, Long noticeDocumentId) {}

    /** 单据明细按库存单位登记的数量。 */
    record Line(Long id, String material, String unit, BigDecimal qty) {}

    /** 实物库存操作的主键、原单行、库存行、库位、批次与发生时间。 */
    record Movement(Long id, Long billId, String billNo, Long lineId, Long stockId, String proof,
                    String material, String unit, String warehouse, String site, String batch,
                    BigDecimal qty, LocalDateTime postedAt, String billType) {}

    String SCOPE = "tenant_id=#{tenant} AND factory_code=#{factory} AND del_flag='0'";
    String NUMBERS = "<foreach collection='numbers' item='n' open='(' separator=',' close=')'>#{n}</foreach>";

    String HEAD = "SELECT b.id, b.bill_no AS number, ";
    String SOURCE = " AS direction, b.warehouse_code AS warehouse, b.state, b.document_table, b.document_id,"
            + " b.notice_id, n.id AS matched_notice_id, n.document_table AS notice_document_table,"
            + " n.document_id AS notice_document_id ";
    String NOTICE_SCOPE = " ON n.id=b.notice_id AND n.tenant_id=b.tenant_id AND n.factory_code=b.factory_code"
            + " AND n.del_flag='0' WHERE b.tenant_id=#{tenant} AND b.factory_code=#{factory} AND b.del_flag='0'";

    /** 单号精确匹配，连同原通知的来源一起取证，避免将已认领的收发单作为无来源单核对。 */
    @Select("<script>" + HEAD + "'OUT'" + SOURCE + " FROM mom_wms.wms_out_bill b LEFT JOIN mom_wms.wms_out_notice n"
            + NOTICE_SCOPE + " AND b.bill_type='other_out' AND b.bill_no IN " + NUMBERS
            + " UNION ALL " + HEAD + "'IN'" + SOURCE + " FROM mom_wms.wms_in_bill b LEFT JOIN mom_wms.wms_in_notice n"
            + NOTICE_SCOPE + " AND b.bill_type='other_in' AND b.bill_no IN " + NUMBERS + " LIMIT 25</script>")
    List<Bill> bills(@Param("tenant") Long tenant, @Param("factory") String factory,
                     @Param("numbers") List<String> numbers);

    /** 入、出明细使用固定表，数据不足或超过单次预算均不得按部分记录结算。 */
    @Select("<script>SELECT id, mat_code AS material, mat_unit AS unit, mat_num::numeric AS qty FROM "
            + "<choose><when test='outbound'>mom_wms.wms_out_bill_detail</when>"
            + "<otherwise>mom_wms.wms_in_bill_detail</otherwise></choose> WHERE " + SCOPE
            + " AND bill_id=#{id} ORDER BY id LIMIT 201</script>")
    List<Line> lines(@Param("tenant") Long tenant, @Param("factory") String factory,
                     @Param("id") Long id, @Param("outbound") boolean outbound);

    /** 同号历史流水若缺少原单行或库存行，本次须显示待核。 */
    @Select("SELECT id, bill_id, bill_no, bill_detail_id AS line_id, source_stock_id AS stock_id,"
            + " stock_proof_type AS proof, mat_code AS material, mat_unit AS unit, warehouse_code AS warehouse,"
            + " site_code AS site, mat_batch AS batch, mat_num::numeric AS qty, create_time AS posted_at, bill_type"
            + " FROM mom_wms.wms_inout_flow WHERE " + SCOPE
            + " AND operate_type=#{direction} AND (bill_id=#{id} OR (bill_no=#{number} AND warehouse_code=#{warehouse}))"
            + " ORDER BY id LIMIT #{limit}")
    List<Movement> movements(@Param("tenant") Long tenant, @Param("factory") String factory,
                             @Param("id") Long id, @Param("number") String number, @Param("warehouse") String warehouse,
                             @Param("direction") String direction, @Param("limit") int limit);
}
