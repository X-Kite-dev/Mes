package com.kitex.mom.mes.mapper;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.kitex.common.data.datascope.MomBaseMapper;
import com.kitex.mom.mes.dto.AndonNoticeResp;
import com.kitex.mom.mes.entity.MesAndonRecordEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface MesAndonRecordMapper extends MomBaseMapper<MesAndonRecordEntity> {

    /** 创建请求的去重范围沿数据库中的租户和原请求号。 */
    @Select("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(#{key}, 0))")
    int lockCreateRequest(@Param("key") String key);

    /**
     * 安灯处理记录
     *
     * @param page
     * @param query
     * @return
     */
    IPage<AndonNoticeResp> noticePage(Page<AndonNoticeResp> page, @Param("query") AndonNoticeResp query, @Param("staffCode") String staffCode, @Param("states") List<String> stateList, @Param("factoryCode") String factoryCode);

}
