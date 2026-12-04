package com.kitex.mom.mes.mapper;

import com.kitex.mom.mes.dto.MesDispatchHistoryDTO.Query;
import com.kitex.mom.mes.dto.MesDispatchReportOutputDTO;
import com.kitex.mom.mes.dto.MesReworkPieceSource;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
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
	/** 只认原报工唯一的实物余额；质量事件须已在同工单工序应用，实物仍处于质量锁定。 */
	@InterceptorIgnore(tenantLine = "true", dataPermission = "true")
	@Select("""
			WITH candidates AS (
			    SELECT s.* FROM mom_mes.mes_warehouse_live_stock s
			    WHERE s.tenant_id=#{origin.tenantId} AND s.factory_code=#{origin.factoryCode}
			      AND s.source_report_id=#{report} AND s.del_flag='0' AND s.num IS DISTINCT FROM 0
			    LIMIT 2
			)
			SELECT s.id::text AS id, s.warehouse_code, s.site_code
			FROM candidates s
			JOIN mom_mes.mes_task_report r ON r.id=s.source_report_id AND r.tenant_id=s.tenant_id
			  AND r.factory_code=s.factory_code AND r.del_flag='0' AND r.task_code=#{origin.taskCode}
			  AND r.produce_task_code=s.produce_task_code AND r.transfer_code=s.mat_barcode
			JOIN mom_mes.mes_production_good_stock_birth b ON b.stock_id=s.id AND b.tenant_id=s.tenant_id
			  AND b.factory_code=s.factory_code AND b.source_report_id=r.id
			JOIN mom_mes.mes_inspection_event_application a ON a.id=#{event} AND a.tenant_id=s.tenant_id
			  AND a.factory_code=s.factory_code AND a.inspection_id=#{origin.inspectionId}
			  AND a.event_fingerprint=#{fingerprint}
			JOIN mom_mes.mes_inspection_event_state c ON c.id=a.gen_record_id AND c.last_event_id=a.id
			  AND c.tenant_id=a.tenant_id AND c.factory_code=a.factory_code AND c.inspection_id=a.inspection_id
			  AND c.last_fingerprint=a.event_fingerprint AND c.last_sequence=a.sequence_no
			  AND c.task_code=r.task_code AND c.produce_task_code=r.produce_task_code AND c.status='ACTIVE'
			WHERE (SELECT count(*) FROM candidates)=1 AND s.num=1 AND s.status='1'
			  AND s.inspection_status='PENDING' AND s.quality_case_id IS NULL AND s.disposition_hold_id IS NULL
			  AND s.mat_code=#{origin.materialCode} AND s.produce_task_code=#{origin.operationCode}
			  AND s.mat_barcode=#{canonical} AND s.mat_unit=#{unit}
			  AND r.quality_pending_num=1 AND r.quality_released_num=0 AND r.quality_rejected_num=0
			""")
	MesReworkPieceSource.Stock pendingReworkStock(@Param("origin") MesReworkPieceSource.Query origin,
			@Param("event") long event, @Param("fingerprint") String fingerprint, @Param("report") long report,
			@Param("canonical") String canonical, @Param("unit") String unit);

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

		/** 权威查询已证明本笔报工和后生成末检属于同一冻结份额。 */
		private Boolean lateLast;
	}

	/** 按派工的原组织、工单及工序精确读取一笔报工留存的质量依据。 */
	MesTaskReportEntity reportQualitySource(@Param("a") MesTaskArrangeEntity arrange, @Param("reportId") long reportId);

	/** 返回当前 MES 连接有权调用的后生成末检取证章节号，均不可用时为 0。 */
	int lateLastInstalledVersion();

	/** 校验运行角色的原账读取目录，仅在第 551 节已安装并有执行权时调用。 */
	boolean lateLastSourceReady();

	/** 核当前连接的取证版本与原账读取权；缺任一条件时仍可查已写入原报工的任务引用。 */
	default int lateLastProofVersion() {
		int version = lateLastInstalledVersion();
		return version > 0 && lateLastSourceReady() ? version : 0;
	}

	/**
	 * 从已授权的派工和原报工核唯一的后生成末检任务。
	 * @param arrange 当前工厂内已核实的唯一派工
	 * @param reportId 该派工的原有效报工主键
	 * @param proofVersion 已核安装和执行权限的取证章节号
	 * @return 带正式报检记录主键和申请号的任务，来源未核实时为空
	 */
	MesInspectionGenRecordEntity lateLastInspection(@Param("a") MesTaskArrangeEntity arrange,
			@Param("reportId") long reportId, @Param("proofVersion") int proofVersion);

	/**
	 * 核对已授权派工所属的稳定工艺节点及原工单性质。稳定节点必须由同一工单内的唯一实际工序证明。
	 * @param arrange 已核对实际组织及唯一来源的原派工
	 * @return 原生产归属，缺少原工单或实际工序时为空
	 */
	HandoverProductionBasis handoverProductionBasis(@Param("a") MesTaskArrangeEntity arrange);

	/**
	 * @param routeNodeCode 冻结节点编码，旧派工缺失或原工序不一致时为空
	 * @param ordinaryOrder 原工单没有返工来源标记
	 */
	record HandoverProductionBasis(String routeNodeCode, boolean ordinaryOrder) {
	}

	/** 从同组织、工单和实际工序任务按报工主键翻页；原报检及证据指纹由服务逐行核实。 */
	List<InspectionCandidate> inspectionReports(@Param("a") MesTaskArrangeEntity arrange,
			@Param("idPattern") String idPattern, @Param("after") long after, @Param("limit") int limit,
			@Param("late") LateLastOrigin late);

	/**
	 * @param inspectionId 已定位的唯一 QMS 末检任务主键
	 * @param recordId 与本次末检匹配的 MES 生成记录主键
	 * @param requestId 已核实的原建单请求号
	 * @param proofVersion 已核安装和执行权限的取证章节号
	 */
	record LateLastOrigin(long inspectionId, long recordId, String requestId, int proofVersion) {
	}

	/** 反查本厂已成功建立该 QMS 任务的原报检，最多两行以识别歧义。 */
	List<MesInspectionGenRecordEntity> inspectionOrigins(@Param("tenant") Long tenant, @Param("factory") String factory,
			@Param("inspectionId") long inspectionId);

	/** 普通检验任务从已核实的原报检进入，沿相同的工单和实际工序取一页候选。 */
	List<InspectionCandidate> inspectionTaskCandidates(@Param("a") MesInspectionGenRecordEntity origin,
			@Param("idPattern") String idPattern, @Param("after") long after, @Param("limit") int limit,
			@Param("late") LateLastOrigin late);

	/** 入库下钻按主键直接核本工序报工，随后仍须匹配冻结质量凭证。 */
	MesTaskReportEntity inspectionTaskReport(@Param("a") MesInspectionGenRecordEntity origin, @Param("reportId") long reportId);

	/** 从入库和计划下钻的原报工主键校验后生成末检关联，复用列表的同一份额核对。 */
	boolean inspectionTaskLateLastReport(@Param("a") MesInspectionGenRecordEntity origin,
			@Param("reportId") long reportId, @Param("late") LateLastOrigin late);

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
