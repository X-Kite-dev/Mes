package com.kitex.mom.wms.mapper;

import com.kitex.common.data.datascope.MomBaseMapper;
import com.kitex.mom.wms.entity.WmsInNoticeEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface WmsInNoticeMapper extends MomBaseMapper<WmsInNoticeEntity> {
    @Select("SELECT id FROM wms_in_notice WHERE id = #{id} FOR UPDATE")
    Long lockNotice(@Param("id") Long id);

    /** 同一来源请求串行建单。显式 text 兼容 stringtype=unspecified，保持与已部署版本相同的锁键。 */
    @Select("SELECT 1 AS locked FROM pg_advisory_xact_lock(hashtextextended('WMS_IN_NOTICE:' || CAST(#{requestId} AS text), 0))")
    int lockSourceRequest(@Param("requestId") String requestId);
}
