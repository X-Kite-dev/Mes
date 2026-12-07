package com.kitex.mom.qms.mapper;

import com.kitex.mom.qms.dto.inspection.QmsPieceReworkEpochDTO.Command;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 只负责 QMS 新尝试收件事务内的准备和完成。 */
@Mapper
public interface QmsPieceReworkEpochMapper {

    /** 代码先发布时明确报告目录未就绪，避免尝试回落到原返工完工接口。 */
    @Select("""
            SELECT to_regprocedure('mom_qms.prepare_piece_rework_epoch_461(
                bigint,text,bigint,text,text,integer,bigint,bigint,text,text,text,text,text)') IS NOT NULL
                AND to_regprocedure('mom_qms.finish_piece_rework_epoch_461(bigint,text,text,bigint)') IS NOT NULL
                AND to_regprocedure('mom_mes.assert_piece_rework_epoch_authority_461(
                    bigint,text,text,text,integer,bigint,bigint,text,text,text,text,text)') IS NOT NULL
            """)
    boolean installed();

    /** 核对真实 MES 新尝试与历史原件，准备独立复检或回读同号结果。 */
    @Select(value = """
            SELECT mom_qms.prepare_piece_rework_epoch_461(#{tenant}, #{factory}, #{receipt},
                #{command.caseRequestId}, #{command.completionRequestId}, #{command.completionVersion},
                #{report}, #{outbox}, #{command.completionFingerprint}, #{command.mesTaskCode},
                #{command.mesProduceTaskCode}, #{command.processCode}, #{command.processName})::text
            """, affectData = true)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    String prepare(@Param("tenant") long tenant, @Param("factory") String factory,
            @Param("receipt") long receipt, @Param("report") long report,
            @Param("outbox") long outbox, @Param("command") Command command);

    /** 校验本事务新建复检的身份、冻结标准和不可变 CREATE 后确认永久收件。 */
    @Select(value = """
            SELECT mom_qms.finish_piece_rework_epoch_461(#{tenant}, #{factory}, #{request}, #{inspection})::text
            """, affectData = true)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    String finish(@Param("tenant") long tenant, @Param("factory") String factory,
            @Param("request") String request, @Param("inspection") long inspection);
}
