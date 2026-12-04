package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mes.dto.MesDispatchedOrderProgressDTO.InitialBox;
import com.kitex.mom.mes.dto.MesDispatchedOrderProgressDTO.ReportPackaging;
import com.kitex.mom.mes.dto.MesReportReverseRequestDTO.PackedBox;
import com.kitex.mom.mes.entity.MesPackagingSealEntity;
import com.kitex.mom.mes.entity.MesPackagingSealMemberEntity;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.entity.MesWrapEntity;
import com.kitex.mom.mes.entity.MesWrapRecordEntity;
import com.kitex.mom.mes.enums.ReportModeEnum;
import com.kitex.mom.mes.mapper.MesPackagingSealMapper;
import com.kitex.mom.mes.mapper.MesPackagingSealMemberMapper;
import com.kitex.mom.mes.mapper.MesWrapMapper;
import com.kitex.mom.mes.mapper.MesWrapRecordMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 从一笔已经核对归属的末序报工查永久初封成员，以及该笔目前仍在各箱内的实物。 */
@Component
@RequiredArgsConstructor
class MesReportPackagingReader {
    private final MesWrapRecordMapper records;
    private final MesPackagingSealMemberMapper members;
    private final MesPackagingSealMapper seals;
    private final MesWrapMapper wraps;

    /** 调用方已验证接单、末序及权限。封箱成员用初封时的数量，移箱后只汇总本报工的当前余额。 */
    ReportPackaging read(MesTaskEntity task, Long operationId, MesTaskReportEntity report) {
        require(report.getTransferCode() != null && !report.getTransferCode().isBlank(), "原报工缺少可核对的包装标识");
        var rows = records.selectList(MesReportPackagingCorrection.contents(report).last("LIMIT 1001"));
        require(rows.size() <= 1000, "包装记录超过完整核账范围");
        ReportModeEnum mode = null;
        if (report.getReportMode() != null && !report.getReportMode().isBlank()) {
            try {
                mode = ReportModeEnum.fromCode(report.getReportMode());
            } catch (IllegalArgumentException ex) {
                throw new CheckedException("原报工的对象模式无法识别");
            }
            require(mode.isPackaging(), "该笔报工不属于包装模式");
        } else {
            require(!rows.isEmpty(), "历史报工未留存可核对的包装记录");
        }

        String effective = MesBoxReportSources.currentReport(report).effective();
        var current = MesReportPackagingCorrection.currentPacking(report, rows, mode, effective);
        var links = members.selectList(new LambdaQueryWrapper<MesPackagingSealMemberEntity>()
                .eq(MesPackagingSealMemberEntity::getTenantId, task.getTenantId())
                .eq(MesPackagingSealMemberEntity::getFactoryCode, task.getFactoryCode())
                .eq(MesPackagingSealMemberEntity::getReportId, report.getId())
                .orderByAsc(MesPackagingSealMemberEntity::getRecordId).last("LIMIT 1001"));
        require(links.size() <= 1000, "初封成员超过完整核账范围");
        List<InitialBox> initial = initialBoxes(task, report, rows, links, current.boxes());
        return new ReportPackaging(task.getTenantId().toString(), task.getFactoryCode(), task.getId().toString(),
                task.getCode(), task.getSourceRequestId(), operationId.toString(), report.getId().toString(),
                report.getTransferCode(), report.getReportUnit(), effective, initial, current);
    }

    /** 按初封成员的原记录主键关联永久回执，现存箱码不能替代历史初封依据。 */
    private List<InitialBox> initialBoxes(MesTaskEntity task, MesTaskReportEntity report, List<MesWrapRecordEntity> rows,
            List<MesPackagingSealMemberEntity> links, List<PackedBox> currentBoxes) {
        Set<String> boxCodes = currentBoxes.stream().map(PackedBox::code).collect(Collectors.toSet());
        var roots = rows.stream().filter(row -> row.getSourceRecordId() == null)
                .collect(Collectors.toMap(MesWrapRecordEntity::getId, Function.identity()));
        var sealIds = links.stream().map(MesPackagingSealMemberEntity::getSealId).collect(Collectors.toSet());
        var headers = sealIds.isEmpty() ? List.<MesPackagingSealEntity>of() : seals.selectList(
                new LambdaQueryWrapper<MesPackagingSealEntity>()
                        .select(MesPackagingSealEntity::getId, MesPackagingSealEntity::getTaskCode,
                                MesPackagingSealEntity::getProduceTaskCode, MesPackagingSealEntity::getArrangeCode,
                                MesPackagingSealEntity::getRequestId, MesPackagingSealEntity::getWrapId,
                                MesPackagingSealEntity::getWrapCode)
                        .eq(MesPackagingSealEntity::getTenantId, task.getTenantId())
                        .eq(MesPackagingSealEntity::getFactoryCode, task.getFactoryCode())
                        .eq(MesPackagingSealEntity::getAcceptedStatus, "ACCEPTED")
                        .in(MesPackagingSealEntity::getId, sealIds));
        var byId = headers.stream().collect(Collectors.toMap(MesPackagingSealEntity::getId, Function.identity()));
        headers.forEach(header -> boxCodes.add(header.getWrapCode()));
        var boxes = boxCodes.isEmpty() ? List.<MesWrapEntity>of() : wraps.selectList(new LambdaQueryWrapper<MesWrapEntity>()
                .select(MesWrapEntity::getWrapCode, MesWrapEntity::getId)
                .eq(MesWrapEntity::getTenantId, task.getTenantId()).eq(MesWrapEntity::getFactoryCode, task.getFactoryCode())
                .in(MesWrapEntity::getWrapCode, boxCodes));
        require(boxes.size() == boxCodes.size()
                        && boxes.stream().map(MesWrapEntity::getWrapCode).distinct().count() == boxes.size(),
                "本厂包装箱档缺失或箱码不唯一");
        var boxIds = boxes.stream().collect(Collectors.toMap(MesWrapEntity::getWrapCode, MesWrapEntity::getId));

        List<InitialBox> result = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        for (var link : links) {
            var root = roots.get(link.getRecordId());
            var seal = byId.get(link.getSealId());
            require(root != null && seal != null && seen.add(root.getId())
                    && MesReportPackagingCorrection.matchesProduction(report, root)
                    && Objects.equals(report.getTransferCode(), link.getTransferCode())
                    && Objects.equals(report.getTaskCode(), seal.getTaskCode())
                    && Objects.equals(report.getProduceTaskCode(), seal.getProduceTaskCode())
                    && Objects.equals(report.getArrangeCode(), seal.getArrangeCode())
                    && Objects.equals(root.getWrapCode(), seal.getWrapCode())
                    && seal.getWrapId() != null && seal.getWrapId().equals(boxIds.get(seal.getWrapCode()))
                    && seal.getRequestId() != null && !seal.getRequestId().isBlank()
                    && root.getQuantity() != null && link.getQuantity() != null && link.getQuantity().signum() > 0
                    && link.getQuantity().compareTo(root.getQuantity()) == 0, "初封凭证与原报工或装箱行不一致");
            result.add(new InitialBox(seal.getWrapCode(), seal.getRequestId(), link.getQuantity().stripTrailingZeros().toPlainString()));
        }
        return result;
    }

    private void require(boolean valid, String message) {
        if (!valid) {
            throw new CheckedException(message);
        }
    }
}
