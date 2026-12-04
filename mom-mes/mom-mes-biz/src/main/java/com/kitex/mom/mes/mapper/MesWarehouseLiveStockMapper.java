package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.kitex.common.data.datascope.MomBaseMapper;
import com.kitex.mom.mes.dto.MesLiveStockQueryDTO;
import com.kitex.mom.mes.dto.MesWarehouseFeedDTO;
import com.kitex.mom.mes.entity.MesMaterialReceiptEntity;
import com.kitex.mom.mes.entity.MesWarehouseLiveStockEntity;
import com.kitex.mom.mes.vo.MesWarehouseLiveStockVO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Set;

@Mapper
public interface MesWarehouseLiveStockMapper extends MomBaseMapper<MesWarehouseLiveStockEntity> {

    /**
     * 核本次实际扣量；耗尽行已逻辑归档，不能用过滤del_flag的selectById漏掉零余额。
     * 主键、实际租户及工厂全部限定，不允许省略组织或跨厂读取。
     */
    @Select("SELECT * FROM \"mom_mes\".mes_warehouse_live_stock "
            + "WHERE id=#{stockId} AND tenant_id=#{tenantId} AND factory_code=#{factoryCode}")
    MesWarehouseLiveStockEntity selectOutProof(@Param("stockId") Long stockId,
                                               @Param("tenantId") Long tenantId,
                                               @Param("factoryCode") String factoryCode);

	/** 判断本事务精确原库存、原报工和目标派工是否已经登记整件装配交接。 */
	@Select("SELECT mom_mes.assembly_subassembly_stock_authorized_497(#{tenant}, #{factory}, "
			+ "#{stockId}, #{sourceReportId}, #{targetArrangeId})")
	Boolean assemblySubassemblyAuthorized(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("stockId") Long stockId, @Param("sourceReportId") long sourceReportId,
			@Param("targetArrangeId") long targetArrangeId);

	/** 核旧件实物出库必须使用同事务已登记的原库存、独立放行回执和目标派工。 */
	@Select("SELECT mom_mes.assembly_recovered_component_stock_authorized_503(#{tenant}, #{factory}, "
			+ "#{stockId}, #{releaseReceiptId}, #{targetArrangeId})")
	Boolean assemblyRecoveredComponentAuthorized(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("stockId") long stockId, @Param("releaseReceiptId") long releaseReceiptId,
			@Param("targetArrangeId") long targetArrangeId);

    /** 读取已锁库存关联的原始签收快照。同批不同件按各自签收 ID 解析，避免逐库存远程查询。 */
    @Select("""
            <script>
            SELECT id, notice_id, picking_bill_id, wms_out_detail_id, source_snapshot
            FROM mom_mes.mes_material_receipt
            WHERE tenant_id = #{tenant} AND factory_code = #{factory}
              AND operation_type = 'RECEIVE' AND del_flag = '0' AND id IN
              <foreach collection="ids" item="id" open="(" close=")" separator=",">#{id}</foreach>
            </script>
            """)
    List<MesMaterialReceiptEntity> receiptSources(@Param("tenant") Long tenant, @Param("factory") String factory,
                                                 @Param("ids") Set<Long> receiptIds);

    /** 按实际组织查询可退库存；按工单筛选时逐原库存返回，保留签收与领料归属。 */
    IPage<MesWarehouseFeedDTO> getPageFeedBack(Page<MesWarehouseFeedDTO> pageParam,
            @Param("query") MesWarehouseFeedDTO query, @Param("tenant") Long tenant);

    /**
     * 分页查询-线边库原材料
     *
     * @param page         分页对象
     * @param mesLiveStock 实时库存
     */
    Page<MesWarehouseLiveStockVO> getWmsLiveStockPageByMatRaw(Page page, @Param("query") MesLiveStockQueryDTO mesLiveStock);

    /**
     * 分页查询-线边库类型（在制品、半成品、成品）
     *
     * @param page         分页对象
     * @param mesLiveStock 实时库存
     */
    Page<MesWarehouseLiveStockVO> getWmsLiveStockPageByMatOther(Page page, @Param("query") MesLiveStockQueryDTO mesLiveStock);
}
