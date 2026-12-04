package com.kitex.mom.qms.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.kitex.mom.qms.entity.*;

import org.apache.ibatis.annotations.*;

@Mapper
public interface QmsProcedureDispositionMapper
        extends BaseMapper<QmsProcedureDispositionReceiptEntity> {
    @Select("SELECT mom_qms.mom_procedure_disposition_ready_v1()")
    Integer ready();

    /** 兼容仅安装批级放行的环境，首次逐件办理还须核实际保护。 */
    @Select("SELECT to_regprocedure('mom_qms.rework_piece_disposition_ready_456()') IS NOT NULL")
    boolean pieceDispositionInstalled();

    /** 正式逐件版本须在质量和车间两域同时可用。 */
    @Select("SELECT mom_qms.rework_piece_disposition_ready_456()")
    boolean pieceDispositionReady();

    /** 仍在交接且未形成正式处置的实物会占用本批余量。 */
    @Select("SELECT mom_qms.pending_rework_piece_456(#{tenant},#{factory},#{task})")
    boolean unsettledPieces(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long task);

    /** 在本厂原样本上回读待确认件、处置明细及实际返工协调进度。 */
    @Select("""
            SELECT p.application_id::text, r.request_id,r.tenant_id::text,r.factory_code,r.task_id::text,
                   p.piece_id::text,p.canonical,p.report_id::text,p.issue_no,p.proof_id::text,p.reason,d.handle_record_id::text AS handle_id,
                   t.handle_num AS handled,t.usable_num AS usable,t.num-t.handle_num AS remaining,
                   o.status AS order_status,o.mes_task_code AS rework_code,o.reinspection_task_id::text AS reinspection_id
            FROM mom_qms.posted_rework_piece_456(#{tenant},#{factory},#{task},#{request}) p
            JOIN mom_qms.qms_rework_piece_request r ON r.id=p.application_id
            JOIN mom_qms.qms_inspection_procedure_task t ON (t.tenant_id,t.factory_code,t.id)=(r.tenant_id,r.factory_code,r.task_id)
            LEFT JOIN mom_qms.qms_procedure_disposition_receipt d ON d.request_id='PIECE-RW-'||r.request_id
              AND (d.tenant_id,d.factory_code,d.task_id)=(r.tenant_id,r.factory_code,r.task_id)
              AND d.payload::jsonb->>'kind'='REWORK'
            LEFT JOIN mom_qms.qms_rework_order o ON o.inspection_type='PROCEDURE' AND o.del_flag='0'
              AND (o.tenant_id,o.factory_code,o.inspection_task_id,o.handle_record_id)
                  =(d.tenant_id,d.factory_code,d.task_id,d.handle_record_id)
            WHERE p.piece_id=#{piece} AND t.del_flag='0'
            """)
    com.kitex.mom.qms.dto.QmsReworkPieceDisposition.Detail postedPiece(@Param("tenant") long tenant,
            @Param("factory") String factory, @Param("task") long task, @Param("piece") long piece, @Param("request") String request);

    /** 老版本工厂可继续办理原放行处置。 */
    @Select("SELECT to_regclass('mom_qms.qms_rework_piece_request') IS NOT NULL")
    boolean pieceRequestsInstalled();

    /** 批量接受无法区分已申请返工的那一件，持原任务锁复核。 */
    @Select("""
            SELECT EXISTS (SELECT 1 FROM mom_qms.qms_rework_piece_request
            WHERE tenant_id=#{tenant} AND factory_code=#{factory} AND task_id=#{task} AND status='REQUESTED')
            """)
    boolean pendingPieceRequest(@Param("tenant") long tenant, @Param("factory") String factory, @Param("task") long task);

    @Select(
            "SELECT * FROM mom_qms.qms_procedure_disposition_receipt WHERE tenant_id=#{tenant} AND"
                    + " factory_code=#{factory} AND request_id=#{request}")
    QmsProcedureDispositionReceiptEntity receipt(
            @Param("tenant") Long tenant,
            @Param("factory") String factory,
            @Param("request") String request);

    @Select(
            "SELECT * FROM mom_qms.qms_inspection_procedure_task WHERE id=#{id} AND"
                    + " tenant_id=#{tenant} AND factory_code=#{factory} AND del_flag='0'")
    QmsInspectionProcedureTaskEntity parent(
            @Param("id") Long id, @Param("tenant") Long tenant, @Param("factory") String factory);

    @Select(
            "SELECT * FROM mom_qms.qms_inspection_procedure_task WHERE id=#{id} AND"
                + " tenant_id=#{tenant} AND factory_code=#{factory} AND del_flag='0' FOR UPDATE")
    QmsInspectionProcedureTaskEntity parentLocked(
            @Param("id") Long id, @Param("tenant") Long tenant, @Param("factory") String factory);

    @Select(
            "SELECT COUNT(*) FROM mom_qms.qms_bad_info WHERE resource_task_id=#{id} AND"
                + " resource_type='PROCEDURE' AND tenant_id=#{tenant} AND factory_code=#{factory}"
                + " AND del_flag='0'")
    int linkedCases(
            @Param("id") Long id, @Param("tenant") Long tenant, @Param("factory") String factory);

    @Select(
            "SELECT COUNT(*) FROM mom_qms.qms_inspection_revision_run WHERE task_id=#{id} AND"
                    + " tenant_id=#{tenant} AND factory_code=#{factory} AND phase NOT"
                    + " IN('DONE','STOPPED')")
    int activeRevision(
            @Param("id") Long id, @Param("tenant") Long tenant, @Param("factory") String factory);

    /** 执行中和投递结果未知时保护原任务；实物已入账的历史行在质量申请办结后释放。 */
    @Select("""
            SELECT count(*) FROM mom_qms.qms_disposition_return_preparation p
            WHERE p.tenant_id=#{tenant} AND p.factory_code=#{factory} AND p.task_id=#{id} AND p.phase<>'CANCELED'
              AND NOT EXISTS (
                  SELECT 1 FROM mom_qms.qms_disposition_return r
                  WHERE r.id=p.id AND r.tenant_id=p.tenant_id AND r.factory_code=p.factory_code
                    AND r.task_id=p.task_id AND r.status='COMPLETED'
              )
            """)
    int activeDispositionPreparation(@Param("id") Long id, @Param("tenant") Long tenant,
            @Param("factory") String factory);


    @Select(
            "SELECT * FROM mom_qms.qms_inspection_procedure_handle_record WHERE id=#{id} AND"
                    + " tenant_id=#{tenant} AND factory_code=#{factory}")
    QmsInspectionProcedureHandleRecordEntity handleRecord(
            @Param("id") Long id, @Param("tenant") Long tenant, @Param("factory") String factory);

    @Select(
            "SELECT * FROM mom_qms.qms_inspection_procedure_history WHERE id=#{id} AND"
                    + " tenant_id=#{tenant} AND factory_code=#{factory}")
    QmsInspectionProcedureHistoryEntity history(
            @Param("id") Long id, @Param("tenant") Long tenant, @Param("factory") String factory);

    @Select(
            "SELECT * FROM mom_qms.qms_inspection_event WHERE id=#{id} AND tenant_id=#{tenant} AND"
                    + " factory_code=#{factory}")
    QmsInspectionEventEntity event(
            @Param("id") Long id, @Param("tenant") Long tenant, @Param("factory") String factory);

    @Select(
            "SELECT status FROM mom_qms.qms_inspection_event_outbox WHERE id=#{id} AND"
                    + " tenant_id=#{tenant} AND factory_code=#{factory}")
    String delivery(
            @Param("id") Long id, @Param("tenant") Long tenant, @Param("factory") String factory);

    @Insert(
            "INSERT INTO"
                + " mom_qms.qms_inspection_procedure_handle_record(id,tenant_id,factory_code,task_id,request_id,handle_num,handle_result,handle_remark,handle_person_id,handle_person_name,handle_time,status,create_by,create_time,del_flag)"
                + " VALUES(#{id},#{tenantId},#{factoryCode},#{taskId},#{requestId},#{handleNum},#{handleResult},#{handleRemark},#{handlePersonId},#{handlePersonName},#{handleTime},#{status},#{createBy},#{handleTime},'0')")
    int insertRecord(QmsInspectionProcedureHandleRecordEntity e);

    @Insert(
            "INSERT INTO"
                + " mom_qms.qms_inspection_procedure_history(id,tenant_id,factory_code,task_id,type,num,time,qualified_status,detail_name,create_by,create_time,del_flag)"
                + " VALUES(#{id},#{tenantId},#{factoryCode},#{taskId},#{type},#{num},#{time},NULL,#{detailName},#{createBy},#{time},'0')")
    int insertHistory(QmsInspectionProcedureHistoryEntity e);

    @Update(
            "UPDATE mom_qms.qms_inspection_procedure_task SET"
                + " result=#{task.result},status=#{task.status},usable_num=#{task.usableNum},handle_num=#{task.handleNum},handle_result=#{task.handleResult},update_by=#{actor},update_time=CURRENT_TIMESTAMP"
                + " WHERE id=#{task.id} AND tenant_id=#{task.tenantId} AND"
                + " factory_code=#{task.factoryCode} AND del_flag='0' AND result='UN_QUALIFIED' AND"
                + " status='UNHANDLED' AND num=#{task.num} AND usable_num=#{usable} AND"
                + " handle_num=#{handled}")
    int updateTask(
            @Param("task") QmsInspectionProcedureTaskEntity task,
            @Param("usable") int usable,
            @Param("handled") int handled,
            @Param("actor") String actor);
}
