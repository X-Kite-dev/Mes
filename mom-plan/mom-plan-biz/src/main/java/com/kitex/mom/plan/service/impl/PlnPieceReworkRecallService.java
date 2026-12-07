package com.kitex.mom.plan.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mdm.dto.MdmFactoryAccessCheck;
import com.kitex.mom.mdm.enums.FactoryModelPermissionEnum;
import com.kitex.mom.mdm.feign.RemoteMdmFactoryAccessService;
import com.kitex.mom.plan.dto.PlanPieceReworkRecallDTO;
import com.kitex.mom.plan.mapper.PlnPieceReworkRecallMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.Objects;

/**
 * 在原异岗复核人的实际组织下办理一次计划冲减。数据库同时核对已冻结的 MES 批准和 QMS 撤回复检。
 */
@Service
@RequiredArgsConstructor
public class PlnPieceReworkRecallService {

    private final PlnPieceReworkRecallMapper recalls;
    private final RemoteMdmFactoryAccessService factories;
    private final ObjectMapper json;

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public PlanPieceReworkRecallDTO.Receipt compensate(PlanPieceReworkRecallDTO.Command command) {
        var user = SecurityUtils.getUser();
        Long tenant = TenantContextHolder.getTenantId();
        String factory = FactoryContextHolder.getFactoryCode();
        if (user == null || user.getId() == null || user.getId() <= 0
                || tenant == null || tenant <= 0 || !Objects.equals(tenant, user.getTenantId())
                || TenantContextHolder.getTenantSkip() || Boolean.TRUE.equals(FactoryContextHolder.getFactorySkip())
                || !StringUtils.hasText(factory) || command == null || !Objects.equals(factory, command.factoryCode())) {
            throw new CheckedException("须由原复核人使用实际工厂权限办理返工计划冲减");
        }

        R<Boolean> access = factories.check(new MdmFactoryAccessCheck().setUserId(user.getId())
                .setFactoryCode(factory).setRequiredPermission(FactoryModelPermissionEnum.WRITE.getCode()));
        if (access == null || !access.isOk() || !Boolean.TRUE.equals(access.getData())) {
            throw new CheckedException("当前复核人没有该工厂写权限，或工厂授权暂不可核对");
        }
        if (!recalls.installed()) {
            throw new CheckedException("计划冲减原件目录尚未部署");
        }

        // 正轮由数据库根据真实送达原件分流。升级前仍允许首轮沿原合同办理。
        String result = recalls.roundAwareInstalled()
                ? recalls.compensateRound(tenant, user.getId(), command)
                : recalls.compensate(tenant, user.getId(), command);
        if (!StringUtils.hasText(result)) {
            throw new CheckedException("尚未取得本次计划冲减原回执");
        }
        try {
            var receipt = json.readValue(result, PlanPieceReworkRecallDTO.Receipt.class);
            if (receipt == null || !"COMPENSATED".equals(receipt.phase()) || !"-1".equals(receipt.quantityDelta())
                    || !Objects.equals(receipt.requestId(), command.withdrawalRequestId())
                    || !Objects.equals(receipt.reportId(), Objects.toString(command.reportId(), null))
                    || !Objects.equals(receipt.issueNo(), command.issueNo())
                    || !Objects.equals(receipt.positiveReceiptId(), Objects.toString(command.originalPlanReceiptId(), null))
                    || !Objects.equals(receipt.positiveRequestId(), command.originalPlanRequestId())) {
                throw new CheckedException("计划冲减回执与原报工及计划回执不一致");
            }
            return receipt;
        } catch (JsonProcessingException invalid) {
            throw new CheckedException("计划冲减回执格式不一致，请核对升级版本", invalid);
        }
    }
}
