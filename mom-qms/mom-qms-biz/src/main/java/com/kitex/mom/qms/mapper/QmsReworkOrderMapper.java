package com.kitex.mom.qms.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.kitex.mom.qms.entity.QmsReworkOrderEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface QmsReworkOrderMapper extends BaseMapper<QmsReworkOrderEntity> {

    /** 已持有协调单锁时，防止旧完工、旧结果和同步重试继续操作已撤回的复检。 */
    default boolean isTerminalPieceRework(QmsReworkOrderEntity order) {
        return order != null && "PROCEDURE".equals(order.getInspectionType())
                && withdrawalFenceInstalled()
                && isPieceReworkWithdrawn(order.getTenantId(), order.getFactoryCode(), order.getId());
    }

    /** 滚动升级期间允许原有返工在尚未安装撤回账的数据库继续运行。 */
    @Select("SELECT to_regprocedure('mom_qms.piece_rework_withdrawn_460(bigint,text,bigint)') IS NOT NULL")
    boolean withdrawalFenceInstalled();

    /** 按实际组织及原协调单检查已办撤回收件。 */
    @Select("SELECT mom_qms.piece_rework_withdrawn_460(#{tenant}, #{factory}, #{order})")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    boolean isPieceReworkWithdrawn(
            @Param("tenant") Long tenant, @Param("factory") String factory, @Param("order") Long order);
}
