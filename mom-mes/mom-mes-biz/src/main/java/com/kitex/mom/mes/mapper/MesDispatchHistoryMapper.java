package com.kitex.mom.mes.mapper;

import com.kitex.mom.mes.dto.MesDispatchHistoryDTO.Query;
import com.kitex.mom.mes.dto.MesDispatchReportOutputDTO;
import com.kitex.mom.mes.entity.MesDispatchHistoryNoteEntity;
import com.kitex.mom.mes.entity.MesInspectionGenRecordEntity;
import com.kitex.mom.mes.entity.MesStationPassRecordEntity;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.entity.MesProduceTaskEntity;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import lombok.Getter;
import lombok.Setter;
import org.apache.ibatis.annotations.*;

import java.util.List;

@Mapper
public interface MesDispatchHistoryMapper {
	/** 原报工及其派工班次的只读查询结果，保留全部质量证据以便逐笔核验。 */
	@Getter
	@Setter
	class InspectionCandidate extends MesTaskReportEntity {
		/** 同组织、工单和实际工序内唯一匹配的派工班次编码。 */
		private String shiftCode;

		/** 原派工留存的班次名称。 */
		private String shiftName;

		/** 本次单件查询的所有命中是否都把输入码记为规范码，含已冲销的同码旧报工。 */
		private Boolean canonicalMatchOnly;
	}

	/** 按派工的原组织、工单及工序精确读取一笔报工留存的质量依据。 */
	MesTaskReportEntity reportQualitySource(@Param("a") MesTaskArrangeEntity arrange, @Param("reportId") long reportId);

	/** 从同组织、工单和实际工序任务按报工主键翻页；原报检及证据指纹由服务逐行核实。 */
	List<InspectionCandidate> inspectionReports(@Param("a") MesTaskArrangeEntity arrange,
			@Param("idPattern") String idPattern, @Param("after") long after, @Param("limit") int limit);

	/** 反查本厂已成功建立该 QMS 任务的原报检，最多两行以识别歧义。 */
	List<MesInspectionGenRecordEntity> inspectionOrigins(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("inspectionId") long inspectionId);

	/** 普通检验任务从已核实的原报检进入，沿相同的工单和实际工序取一页候选。 */
	List<InspectionCandidate> inspectionTaskCandidates(@Param("a") MesInspectionGenRecordEntity origin,
			@Param("idPattern") String idPattern, @Param("after") long after, @Param("limit") int limit);

	/** 入库下钻按主键直接核本工序报工，随后仍须匹配冻结质量凭证。 */
	MesTaskReportEntity inspectionTaskReport(@Param("a") MesInspectionGenRecordEntity origin, @Param("reportId") long reportId);

	/** 在本次送检的整个工序中按原报工规范码或当次提交码精确查找，最多两行用于识别歧义。 */
	List<InspectionCandidate> inspectionPieceReports(@Param("a") MesInspectionGenRecordEntity origin,
			@Param("idPattern") String idPattern, @Param("identifier") String identifier);

	/** 找出本组织中引用指定报工的原过站记录，供服务逐项核实派工、请求、单件码与过站数量。 */
	@Select("""
			SELECT id, request_id, task_code, produce_task_code, arrange_code, report_mode, transfer_code,
			       result, pass_quantity, execution_kind, validation_snapshot
			FROM mom_mes.mes_station_pass_record
			WHERE tenant_id = #{a.tenantId} AND factory_code = #{a.factoryCode}
			  AND report_id = #{reportId} AND del_flag = '0'
			ORDER BY id LIMIT 2
			""")
	List<MesStationPassRecordEntity> inspectionPiecePasses(@Param("a") MesInspectionGenRecordEntity origin,
			@Param("reportId") long reportId);

	/** 仅核对快照中的原报检主键，不按同物料或同阶段反查候选。 */
	default List<MesInspectionGenRecordEntity> qualityRecords(MesTaskArrangeEntity arrange, List<Long> ids) {
		return scopedQualityRecords(arrange.getTenantId(), arrange.getFactoryCode(), arrange.getTaskCode(),
				arrange.getProduceTaskCode(), ids);
	}

	/** 从已核实的组织、工单及工序定位成功建单的报检记录，只读取报工原件引用的主键。 */
	List<MesInspectionGenRecordEntity> scopedQualityRecords(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("taskCode") String taskCode, @Param("operationCode") String operationCode, @Param("ids") List<Long> ids);

    List<MesTaskArrangeEntity> page(@Param("tenant") Long tenant, @Param("factory") String factory,
                                    @Param("q") Query query, @Param("limit") int limit, @Param("offset") long offset);

    long total(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("q") Query query);

	/** 核对历史报工保存的编码在原组织内能唯一追到工单、工序及派工，不加载工程快照。 */
	boolean uniqueReportSource(@Param("a") MesTaskArrangeEntity arrange);

	/** 按原派工的组织、工单、工序任务和派工编码汇总所有页的报工，不重复累计冲销操作流水。 */
	List<MesDispatchReportOutputDTO.Summary> reportTotals(@Param("a") MesTaskArrangeEntity arrange);

	/** 与汇总使用同一报工来源、有效量口径和读取快照，按发生时刻及主键稳定分页。 */
	List<MesDispatchReportOutputDTO.Entry> reportPage(@Param("a") MesTaskArrangeEntity arrange,
			@Param("limit") int limit, @Param("offset") long offset);

    @Select("SELECT * FROM mom_mes.mes_task_arrange WHERE tenant_id=#{tenant} AND factory_code=#{factory} "
            + "AND id=#{id} AND del_flag='0'")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    MesTaskArrangeEntity arrange(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("id") Long id);

    @Select("SELECT * FROM mom_mes.mes_task WHERE tenant_id=#{tenant} AND factory_code=#{factory} "
            + "AND code=#{code} AND del_flag='0' LIMIT 2")
    List<MesTaskEntity> tasks(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("code") String code);

    @Select("SELECT * FROM mom_mes.mes_produce_task WHERE tenant_id=#{tenant} AND factory_code=#{factory} "
            + "AND code=#{code} AND task_code=#{task} AND del_flag='0' LIMIT 2")
    List<MesProduceTaskEntity> processes(@Param("tenant") Long tenant, @Param("factory") String factory,
                                         @Param("code") String code, @Param("task") String task);

    @Select("SELECT pg_advisory_xact_lock(hashtextextended(CONCAT('MES_DISPATCH_HISTORY_NOTE:',#{key}),0))")
    void lockRequest(@Param("key") String key);

    @Select("SELECT mom_mes.mom_dispatch_history_ready()")
    Boolean ready();

    @Select("SELECT * FROM mom_mes.mes_dispatch_history_note WHERE tenant_id=#{tenant} AND factory_code=#{factory} "
            + "AND request_id=#{request} AND del_flag='0'")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    MesDispatchHistoryNoteEntity noteRequest(@Param("tenant") Long tenant, @Param("factory") String factory,
                                             @Param("request") String request);

    @Select("SELECT * FROM mom_mes.mes_dispatch_history_note WHERE tenant_id=#{tenant} AND factory_code=#{factory} "
            + "AND arrange_id=#{id} AND del_flag='0' ORDER BY create_time DESC,id DESC LIMIT #{limit} OFFSET #{offset}")
    List<MesDispatchHistoryNoteEntity> notes(@Param("tenant") Long tenant, @Param("factory") String factory,
                                             @Param("id") Long id, @Param("limit") int limit, @Param("offset") long offset);

    @Select("SELECT COUNT(*) FROM mom_mes.mes_dispatch_history_note WHERE tenant_id=#{tenant} AND factory_code=#{factory} "
            + "AND arrange_id=#{id} AND del_flag='0'")
    long noteTotal(@Param("tenant") Long tenant, @Param("factory") String factory, @Param("id") Long id);

    @Insert("INSERT INTO mom_mes.mes_dispatch_history_note(id,tenant_id,factory_code,arrange_id,arrange_code,task_code,"
            + "produce_task_code,request_id,request_hash,actor_id,actor_code,note,source_fingerprint,source_snapshot,create_time,del_flag) "
            + "VALUES(#{id},#{tenantId},#{factoryCode},#{arrangeId},#{arrangeCode},#{taskCode},#{produceTaskCode},#{requestId},"
            + "#{requestHash},#{actorId},#{actorCode},#{note},#{sourceFingerprint},#{sourceSnapshot},#{createTime},'0')")
    int insertNote(MesDispatchHistoryNoteEntity note);
}
