package com.kitex.mom.qms.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.qms.dto.QmsMesCaseDecisionSnapshot;
import com.kitex.mom.qms.entity.QmsBadInfoDetailEntity;
import com.kitex.mom.qms.entity.QmsBadInfoEntity;
import com.kitex.mom.qms.entity.QmsMesReceiptReconcileEntity;
import com.kitex.mom.qms.entity.QmsMesReceiptReconcileOperationEntity;
import com.kitex.mom.qms.mapper.QmsMesReceiptReconcileMapper;
import com.kitex.mom.qms.mapper.QmsMesReceiptReconcileOperationMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.Objects;

/** 决策发布时冻结实际QMS正文，推进和恢复均保留同一份永久依据。 */
@Service
@RequiredArgsConstructor
public class QmsMesReceiptReconcileQueue {
    private final QmsMesReceiptReconcileMapper jobs;
    private final QmsMesReceiptReconcileOperationMapper operations;

    public static String hash(String text) {
        try {
            return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static void require(boolean condition, String message) {
        if (!condition) throw new CheckedException(message);
    }

    /** 与MRB发布同事务冻结原决策。旧待办沿原文校验，重投不会改写证据。 */
    @Transactional(rollbackFor = Exception.class)
    public void enqueue(QmsBadInfoEntity info, QmsBadInfoDetailEntity detail) {
        if (!com.kitex.mom.mes.dto.MesInventoryQualityOrigin.isMesResource(info.getResourceType()) || detail.getMesDecisionKey() == null) {
            return;
        }
        jobs.lockKey("QMS-MES-RECONCILE:" + info.getTenantId() + ":" + info.getFactoryCode() + ":" + detail.getId() + ":" + detail.getMesDecisionKey());
        var existing = findDecision(info, detail);
        if (existing != null) {
            validateDecision(info, detail, existing);
            return;
        }
        String snapshot = QmsMesCaseDecisionSnapshot.of(info, detail);
        var job = new QmsMesReceiptReconcileEntity().setFactoryCode(info.getFactoryCode()).setBadId(info.getId()).setDetailId(detail.getId()).setCaseId(info.getResourceTaskId())
                .setNcrNo(info.getNcrNo()).setDecisionKey(detail.getMesDecisionKey()).setDecisionSnapshot(snapshot)
                .setStatus("PENDING").setRevision(0L).setCheckCount(0L).setFailureCount(0).setNextCheckTime(LocalDateTime.now());
        job.setTenantId(info.getTenantId());
        require(jobs.insert(job) == 1, "MES回执对账待办保存失败");
        record(job, "CREATE", null, "CREATE:" + job.getId(), hash(snapshot), "跟踪已提交决策；只读取MES永久回执，不执行实物操作", null, "SYSTEM");
    }

    /**
     * 现场执行、复核和回执同步使用同一冻结原文。只读回调不在QMS持锁的远程事务里建立待办。
     * @param info 已核当前组织的NCR
     * @param detail 已发布且与该NCR一致的分类决定
     * @return 原冻结文本。无历史待办时按当前正式决策生成有明确格式的本地时间文本
     */
    public String publishedSnapshot(QmsBadInfoEntity info, QmsBadInfoDetailEntity detail) {
        if (QmsMesCaseDecisionSnapshot.usesPublishedTime(info.getResourceType())) {
            var original = findDecision(info, detail);
            if (original != null) {
                validateDecision(info, detail, original);
                return original.getDecisionSnapshot();
            }
        }
        return QmsMesCaseDecisionSnapshot.of(info, detail);
    }

    /** 用原案和当前决策验证冻结正文，保留已受理的历史时间表示。 */
    void validateDecision(QmsBadInfoEntity info, QmsBadInfoDetailEntity detail, QmsMesReceiptReconcileEntity job) {
        require(Objects.equals(job.getTenantId(), info.getTenantId()) && Objects.equals(job.getFactoryCode(), info.getFactoryCode())
                && Objects.equals(job.getBadId(), info.getId()) && Objects.equals(job.getCaseId(), info.getResourceTaskId())
                && Objects.equals(job.getDetailId(), detail.getId()) && Objects.equals(job.getDecisionKey(), detail.getMesDecisionKey())
                && QmsMesCaseDecisionSnapshot.matchesPublished(info, detail, job.getDecisionSnapshot()),
                "原MES对账决策的组织、人员或证据已变化，请核对原案");
    }

    private QmsMesReceiptReconcileEntity findDecision(QmsBadInfoEntity info, QmsBadInfoDetailEntity detail) {
        return jobs.selectOne(new LambdaQueryWrapper<QmsMesReceiptReconcileEntity>()
                .eq(QmsMesReceiptReconcileEntity::getTenantId, info.getTenantId())
                .eq(QmsMesReceiptReconcileEntity::getFactoryCode, info.getFactoryCode())
                .eq(QmsMesReceiptReconcileEntity::getDetailId, detail.getId())
                .eq(QmsMesReceiptReconcileEntity::getDecisionKey, detail.getMesDecisionKey()));
    }

    public void record(QmsMesReceiptReconcileEntity job, String type, String before, String request, String fingerprint, String evidence, Long operatorId, String operator) {
        var op = new QmsMesReceiptReconcileOperationEntity().setFactoryCode(job.getFactoryCode()).setReconcileId(job.getId()).setRevision(job.getRevision())
                .setRequestId(request).setFingerprint(fingerprint).setOperationType(type).setBeforeStatus(before).setAfterStatus(job.getStatus()).setEvidence(evidence)
                .setOperatorId(operatorId).setOperatorCode(operator);
        op.setTenantId(job.getTenantId());
        require(operations.insert(op) == 1, "MES回执对账履历保存失败");
    }
}
