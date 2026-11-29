package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.StrUtil;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mdm.enums.DeviceStateEnum;
import com.kitex.mom.mes.dto.MesDeviceGateDecision;
import com.kitex.mom.mes.dto.MesDeviceUnavailableWindowDTO;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.enums.MesDeviceGateStageEnum;
import com.kitex.mom.mes.service.MesDeviceGateRecordService;
import com.kitex.mom.mes.service.MesDeviceGateService;
import com.kitex.mom.tpm.dto.TpmDeviceExecutionStatusDTO;
import com.kitex.mom.tpm.dto.TpmDeviceUnavailableWindowDTO;
import com.kitex.mom.tpm.feign.RemoteTpmDeviceAvailabilityService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** 为开机与派工执行核对本厂设备资格，正式执行将判定和阻断原单写入设备核验记录。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MesDeviceGateServiceImpl implements MesDeviceGateService {

    private static final Set<String> STARTABLE_STATES = Set.of(
            DeviceStateEnum.IDLE.getCode(), DeviceStateEnum.PAUSE.getCode(), DeviceStateEnum.RUNNING.getCode());

    private final RemoteTpmDeviceAvailabilityService availabilityService;
    private final MesDeviceGateRecordService recordService;

	@Override
	public MesDeviceGateDecision previewStart(MesTaskArrangeEntity arrange) {
		return evaluateDispatch(MesDeviceGateStageEnum.START, arrange, null,
				arrange == null ? null : arrange.getActualWorksiteCode());
	}

	@Override
	public MesDeviceGateDecision check(MesDeviceGateStageEnum stage, MesTaskArrangeEntity arrange,
									   String sourceDeviceCode, String worksiteCode) {
		MesDeviceGateDecision decision = evaluateDispatch(stage, arrange, sourceDeviceCode, worksiteCode);
		recordService.record(decision, arrange, arrange.getFactoryCode());
		return decision;
	}

	/** 预览和提交分别重读原单。共用判断本身无写入，正式执行由外层记录一次。 */
	private MesDeviceGateDecision evaluateDispatch(MesDeviceGateStageEnum stage, MesTaskArrangeEntity arrange,
												   String sourceDeviceCode, String worksiteCode) {
		if (arrange == null) {
			throw new CheckedException("未找到需要核验的派工任务");
		}
		String plannedDeviceCode = arrange.getPlannedDeviceCode();
		if (StrUtil.isNotBlank(plannedDeviceCode) || StrUtil.isNotBlank(sourceDeviceCode)) {
			requireOrganization(arrange.getFactoryCode(), arrange);
		}
		String confirmedWorksite = arrange.getActualWorksiteCode();
		String actualWorksite = StrUtil.blankToDefault(worksiteCode,
				StrUtil.blankToDefault(confirmedWorksite, firstCode(arrange.getWorksiteCodes())));
		MesDeviceGateDecision decision = baseDecision(stage, arrange, plannedDeviceCode, actualWorksite);
		if (StrUtil.isNotBlank(worksiteCode)
				&& ((StrUtil.isNotBlank(confirmedWorksite) && !confirmedWorksite.equals(worksiteCode.trim()))
						|| !containsCode(arrange.getWorksiteCodes(), worksiteCode))) {
			return decision.setAllowed(false).setMessage("来源工位[" + worksiteCode
					+ "]与派工任务确认工位不一致");
		}
		if (StrUtil.isBlank(plannedDeviceCode)) {
			if (StrUtil.isNotBlank(sourceDeviceCode)) {
				return decision.setAllowed(false)
						.setMessage("派工任务未锁定设备，禁止接受来源设备[" + sourceDeviceCode + "]");
			}
			return decision.setAllowed(true).setMessage("当前工序无需设备资源，设备运行门放行");
		}
		if (StrUtil.isNotBlank(sourceDeviceCode) && !plannedDeviceCode.equals(sourceDeviceCode.trim())) {
			return decision.setAllowed(false).setMessage("来源设备[" + sourceDeviceCode
					+ "]与APS锁定设备[" + plannedDeviceCode + "]不一致");
		}
		return evaluate(decision);
	}

	@Override
	public MesDeviceGateDecision checkDeviceStart(String deviceCode, String worksiteCode, String factoryCode) {
		MesDeviceGateDecision decision = baseDecision(MesDeviceGateStageEnum.DEVICE_START, null,
				StrUtil.trim(deviceCode), StrUtil.trim(worksiteCode));
		requireOrganization(factoryCode, null);
		if (StrUtil.isBlank(deviceCode) || StrUtil.isBlank(worksiteCode)) {
			decision.setAllowed(false).setMessage("设备开机必须提供设备编码和工位编码");
		} else {
			evaluate(decision);
		}
		recordService.record(decision, null, factoryCode);
		return decision;
	}

	/** 组织来自执行上下文；有派工时须与原派工一致，禁止跨组织写核验账。 */
	private void requireOrganization(String factory, MesTaskArrangeEntity arrange) {
		Long tenant = TenantContextHolder.getTenantId();
		if (tenant == null || tenant <= 0 || TenantContextHolder.getTenantSkip()
				|| Boolean.TRUE.equals(FactoryContextHolder.getFactorySkip()) || StrUtil.isBlank(factory)
				|| !factory.equals(FactoryContextHolder.getFactoryCode())
				|| (arrange != null && !tenant.equals(arrange.getTenantId()))) {
			throw new CheckedException("设备核验需要当前租户和工厂与执行来源一致");
		}
	}

	/** 使用一次 TPM 执行查询同时核实设备身份与各类封锁，服务无有效回执时不能放行。 */
	private MesDeviceGateDecision evaluate(MesDeviceGateDecision decision) {
		try {
			R<TpmDeviceExecutionStatusDTO> response = availabilityService.executionStatus(decision.getDeviceCode());
			if (response == null || !response.isOk() || response.getData() == null) {
				String reason = response == null ? null : response.getMsg();
				return decision.setAllowed(false).setMessage("无法核实设备执行资格："
						+ StrUtil.maxLength(StrUtil.blankToDefault(reason, "TPM 无有效响应"), 500));
			}
			TpmDeviceExecutionStatusDTO status = response.getData();
			if (!Objects.equals(TenantContextHolder.getTenantId(), status.getTenantId())
					|| !Objects.equals(FactoryContextHolder.getFactoryCode(), status.getFactoryCode())
					|| !decision.getDeviceCode().equals(status.getDeviceCode()) || status.getBlockers() == null) {
				return decision.setAllowed(false).setMessage("设备核验回执与当前租户、工厂或设备不符，或缺少封锁结果");
			}
			decision.setDeviceName(status.getDeviceName()).setDeviceState(status.getDeviceState())
					.setDeviceStateName(StrUtil.blankToDefault(DeviceStateEnum.getNameByCode(status.getDeviceState()), "未知状态"));
			List<MesDeviceUnavailableWindowDTO> blockers = executionBlockers(status);
			decision.setUnavailableWindows(blockers);
			if (!blockers.isEmpty()) {
				String reasons = blockers.stream().limit(3)
						.map(this::blockDescription).collect(Collectors.joining("；"));
				return decision.setAllowed(false).setMessage("设备执行受阻：" + reasons);
			}
			if (!Boolean.TRUE.equals(status.getEnabled())) {
				return decision.setAllowed(false).setMessage("设备未启用，禁止生产执行");
			}
			if (!"1".equals(status.getDeviceUsable())) {
				return decision.setAllowed(false).setMessage("设备生产资格不可用，请核对设备恢复记录");
			}
			boolean opening = MesDeviceGateStageEnum.DEVICE_START.name().equals(decision.getStage());
			String state = status.getDeviceState();
			boolean ready = opening ? state != null && STARTABLE_STATES.contains(state)
					: DeviceStateEnum.RUNNING.getCode().equals(state);
			if (!ready) {
				return decision.setAllowed(false).setMessage("设备[" + decision.getDeviceCode() + "]当前为["
						+ decision.getDeviceStateName() + "]，不满足" + stageName(decision.getStage()) + "条件");
			}
			return decision.setAllowed(true).setMessage("设备[" + decision.getDeviceCode() + "]状态["
					+ decision.getDeviceStateName() + "]满足" + stageName(decision.getStage()) + "条件");
		} catch (CheckedException exception) {
			return decision.setAllowed(false).setMessage(StrUtil.maxLength(exception.getMessage(), 500));
		} catch (Exception exception) {
			log.warn("设备执行资格查询失败，设备={}，阶段={}，异常类型={}",
					decision.getDeviceCode(), decision.getStage(), exception.getClass().getSimpleName());
			return decision.setAllowed(false).setMessage("设备执行资格查询失败，请核对设备服务后重试");
		}
	}

	/** 核实每笔原单确属本设备后留存完整快照，操作提示只摘取前几笔。 */
	private List<MesDeviceUnavailableWindowDTO> executionBlockers(TpmDeviceExecutionStatusDTO status) {
		List<MesDeviceUnavailableWindowDTO> blockers = new ArrayList<>();
		for (TpmDeviceUnavailableWindowDTO window : status.getBlockers()) {
			if (window == null || !status.getDeviceCode().equals(window.getDeviceCode())
					|| !status.getFactoryCode().equals(window.getFactoryCode())) {
				throw new CheckedException("设备封锁原单与当前工厂或设备不符");
			}
			blockers.add(new MesDeviceUnavailableWindowDTO()
					.setSourceType(window.getSourceType())
					.setSourceId(window.getSourceId())
					.setSourceCode(window.getSourceCode())
					.setStartTime(window.getStartTime())
					.setEndTime(window.getEndTime())
					.setOpenEnded(window.getOpenEnded())
					.setState(window.getState())
					.setReason(window.getReason()));
		}
		return blockers;
	}

	private String blockDescription(MesDeviceUnavailableWindowDTO block) {
		String source = StrUtil.blankToDefault(block.getSourceCode(), Objects.toString(block.getSourceId(), ""));
		String reason = StrUtil.blankToDefault(block.getReason(), "设备不可用");
		return StrUtil.maxLength(source + " " + reason, 220);
	}

    private MesDeviceGateDecision baseDecision(MesDeviceGateStageEnum stage, MesTaskArrangeEntity arrange,
                                               String deviceCode, String worksiteCode) {
        return new MesDeviceGateDecision()
                .setStage(stage.name())
                .setArrangeCode(arrange == null ? null : arrange.getCode())
                .setProduceTaskCode(arrange == null ? null : arrange.getProduceTaskCode())
                .setWorksiteCode(worksiteCode)
                .setDeviceCode(deviceCode)
                .setDeviceName(arrange == null ? null : arrange.getPlannedDeviceName())
                .setCheckTime(LocalDateTime.now())
                .setUnavailableWindows(List.of());
    }

    private String firstCode(String codes) {
        if (StrUtil.isBlank(codes)) {
            return null;
        }
        return codes.split(",")[0].trim();
    }

    private boolean containsCode(String codes, String candidate) {
        if (StrUtil.isBlank(codes) || StrUtil.isBlank(candidate)) {
            return false;
        }
        return List.of(codes.split(",")).stream().map(String::trim)
                .anyMatch(candidate.trim()::equals);
    }

    private String stageName(String stage) {
        try {
            return MesDeviceGateStageEnum.valueOf(stage).getName();
        } catch (Exception ignored) {
            return stage;
        }
    }
}
