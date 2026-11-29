package com.kitex.mom.plan.mapper;

import com.kitex.common.data.datascope.MomBaseMapper;
import com.kitex.mom.plan.entity.PlnIssueEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 生产计划原单及其历史编号归属查询。 */
@Mapper
public interface PlnIssueMapper extends MomBaseMapper<PlnIssueEntity> {

    /** 反馈仅记录计划号，需同时检查有效及已删除计划是否曾共用此号。 */
    @Select("""
            SELECT count(*) = 1
            FROM (
                SELECT id
                FROM mom_plan.pln_issue
                WHERE tenant_id = #{tenant} AND factory_code = #{factory} AND issue_no = #{issueNo}
                LIMIT 2
            ) owners
            """)
    boolean feedbackOwnerIsUnique(@Param("tenant") Long tenant, @Param("factory") String factory,
                                  @Param("issueNo") String issueNo);
}
