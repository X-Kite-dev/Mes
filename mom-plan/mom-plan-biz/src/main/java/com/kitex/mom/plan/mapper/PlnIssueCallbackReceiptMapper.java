package com.kitex.mom.plan.mapper;

import com.kitex.common.data.datascope.MomBaseMapper;
import com.kitex.mom.plan.entity.PlnIssueCallbackReceiptEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface PlnIssueCallbackReceiptMapper extends MomBaseMapper<PlnIssueCallbackReceiptEntity> {
    /** 相同回传号在事务内串行处理，显式文本类型兼容 stringtype=unspecified 连接。 */
    @Select("SELECT 1 AS locked FROM pg_advisory_xact_lock(hashtextextended('PLN_ISSUE_CALLBACK:' || CAST(#{requestId} AS text), 0))")
    Integer lockRequest(@Param("requestId") String requestId);
}
