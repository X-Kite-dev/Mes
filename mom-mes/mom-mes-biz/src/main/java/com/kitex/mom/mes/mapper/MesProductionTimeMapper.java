package com.kitex.mom.mes.mapper;

import com.kitex.mom.mes.dto.MesProductionTimeDTO.Fact;
import com.kitex.mom.mes.dto.MesProductionTimeDTO.Query;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface MesProductionTimeMapper {

    long orphanedSources(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("q") Query query);

    List<Fact> segments(@Param("tenant") Long tenant, @Param("factory") String factory,
                        @Param("q") Query query, @Param("limit") int limit);

    List<Fact> labor(@Param("tenant") Long tenant, @Param("factory") String factory,
                     @Param("q") Query query, @Param("limit") int limit);

    /** 检查准备账是否已随现场工时章节一起安装。 */
    boolean preparationLedgerExists();

    /** 生产时长排除班组工时办理的实际准备段，历史预留段仍按原状态核对。 */
    List<Fact> segmentsWithPreparationLedger(@Param("tenant") Long tenant, @Param("factory") String factory,
                                            @Param("q") Query query, @Param("limit") int limit);

    /** 旧生产工时口径只取直接加工的有效人时。 */
    List<Fact> processingLabor(@Param("tenant") Long tenant, @Param("factory") String factory,
                              @Param("q") Query query, @Param("limit") int limit);

    /** 取有有效申报且能回查原开始、结束凭证的准备人时，和加工来源互斥。 */
    List<Fact> preparationLabor(@Param("tenant") Long tenant, @Param("factory") String factory,
                                @Param("q") Query query, @Param("limit") int limit);

    /** 工时复核岗位按期间读取原申报全状态，原姓名、区间与派工身份在同一快照内投影。 */
    List<Fact> personLabor(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("q") Query query,
                           @Param("classifiedLabor") boolean classifiedLabor, @Param("limit") int limit);

    /** 统计当前组织无法精确关联原派工的工时申报数，车间及班次无法从孤立来源确认。 */
    long orphanedPersonLabor(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("q") Query query);

    List<Fact> pauses(@Param("tenant") Long tenant, @Param("factory") String factory,
                      @Param("q") Query query, @Param("limit") int limit);

    List<Fact> workpieces(@Param("tenant") Long tenant, @Param("factory") String factory,
                          @Param("q") Query query, @Param("limit") int limit);
}
