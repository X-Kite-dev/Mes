package com.kitex.mom.plan.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.kitex.common.data.datascope.MomBaseMapper;
import com.kitex.mom.plan.entity.PlnIssueCallbackReceiptEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 生产执行回传原账，按相同回传号或同一成品入库命令核对首次受理。 */
@Mapper
public interface PlnIssueCallbackReceiptMapper extends MomBaseMapper<PlnIssueCallbackReceiptEntity> {
    /** 相同回传号在事务内串行处理，显式文本类型兼容 stringtype=unspecified 连接。 */
    @Select("SELECT 1 AS locked FROM pg_advisory_xact_lock(hashtextextended('PLN_ISSUE_CALLBACK:' || CAST(#{requestId} AS text), 0))")
    Integer lockRequest(@Param("requestId") String requestId);

    /** 原命令前缀含来源分隔符，避免相近原号或其他工厂的回执成为本次来源集合。 */
    @InterceptorIgnore(tenantLine = "true", dataPermission = "true")
    @Select("""
            SELECT request_id
            FROM mom_plan.pln_issue_callback_receipt
            WHERE tenant_id=#{tenant} AND factory_code=#{factory} AND del_flag='0'
              AND starts_with(request_id, CAST(#{prefix} AS text))
            """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<String> inboundSourceRequests(@Param("tenant") Long tenant, @Param("factory") String factory,
                                       @Param("prefix") String prefix);
}
