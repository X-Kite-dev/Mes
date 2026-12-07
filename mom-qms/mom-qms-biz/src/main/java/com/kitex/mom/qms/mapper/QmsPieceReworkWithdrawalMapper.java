package com.kitex.mom.qms.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 已批准逐件返工复检撤回的组织校验、事务内门禁与永久收件。 */
@Mapper
public interface QmsPieceReworkWithdrawalMapper {

    /** 按子检验任务、再按协调单加锁，返回已有回执或本事务作废准备。 */
    @Select(value = """
            SELECT mom_qms.prepare_piece_rework_withdrawal(
                #{tenant}, #{factory}, #{caseRequest}, #{completion}, #{request},
                #{approval}, #{fingerprint}, #{operator}, #{account}, #{reason})::text
            """, affectData = true)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    String prepare(
            @Param("tenant") long tenant,
            @Param("factory") String factory,
            @Param("caseRequest") String caseRequest,
            @Param("completion") long completion,
            @Param("request") String request,
            @Param("approval") long approval,
            @Param("fingerprint") String fingerprint,
            @Param("operator") long operator,
            @Param("account") String account,
            @Param("reason") String reason);

    /** 与准备及正式作废在同一事务，验证历史和事件原件并完成撤回收件。 */
    @Select(value = """
            SELECT mom_qms.finish_piece_rework_withdrawal(#{tenant}, #{factory}, #{request})::text
            """, affectData = true)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    String finish(
            @Param("tenant") long tenant,
            @Param("factory") String factory,
            @Param("request") String request);
}
