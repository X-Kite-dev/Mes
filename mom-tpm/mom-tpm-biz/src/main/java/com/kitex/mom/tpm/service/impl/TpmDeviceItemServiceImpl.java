package com.kitex.mom.tpm.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.tpm.entity.TpmCheckItemEntity;
import com.kitex.mom.tpm.entity.TpmDeviceItemEntity;
import com.kitex.mom.tpm.enums.CheckTypeEnum;
import com.kitex.mom.tpm.mapper.TpmCheckItemMapper;
import com.kitex.mom.tpm.mapper.TpmDeviceItemMapper;
import com.kitex.mom.tpm.service.TpmDeviceItemService;
import com.kitex.mom.tpm.service.TpmDeviceMoldRelaService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/** 项目归属取自点巡检主档；新增配置同时核实 MDM 的设备归属。 */
@Service
@RequiredArgsConstructor
public class TpmDeviceItemServiceImpl extends ServiceImpl<TpmDeviceItemMapper, TpmDeviceItemEntity>
		implements TpmDeviceItemService {

	private final TpmDeviceMoldRelaService molds;
	private final TpmInspectionAccess access;
	private final TpmCheckItemMapper items;

	@Override
	public Page<TpmDeviceItemEntity> pageList(Page<TpmDeviceItemEntity> page, TpmDeviceItemEntity query) {
		var scope = access.current(false);
		if (StrUtil.isBlank(query.getDeviceCode())) {
			return page.setRecords(List.of());
		}
		return page.setRecords(baseMapper.bindings(page, scope.tenant(), scope.factory(), query, null));
	}

	@Override
	public List<TpmDeviceItemEntity> exportBindings(TpmDeviceItemEntity query, List<Long> ids) {
		var scope = access.current(false);
		return baseMapper.bindings(null, scope.tenant(), scope.factory(), query, ids);
	}

	@Override
	public List<TpmDeviceItemEntity> getDeviceItemByDeviceCode(String deviceCode, String modeCode, String type) {
		var scope = access.current(false);
		if (StrUtil.isBlank(deviceCode)) {
			throw new CheckedException("请选择实际设备");
		}
		boolean hasMold = StrUtil.isNotBlank(modeCode);
		access.requireDevices(scope, hasMold ? List.of(deviceCode, modeCode) : List.of(deviceCode));
		if (hasMold && molds.getListByDeviceCodes(List.of(deviceCode)).stream()
				.noneMatch(relation -> modeCode.equals(relation.getMoldCode()))) {
			throw new CheckedException("所选模具未绑定至当前设备");
		}
		List<TpmDeviceItemEntity> rows = baseMapper.forDevice(scope.tenant(), scope.factory(),
				hasMold ? modeCode : deviceCode, type);
		if (rows.isEmpty()) {
			throw new CheckedException("当前工厂的设备或模具未配置相应检项，请在设备台账中绑定");
		}
		return rows;
	}

	@Override
	@Transactional(rollbackFor = Exception.class)
	public Boolean saveRela(TpmDeviceItemEntity request) {
		var scope = access.current(true);
		if (request == null || StrUtil.isBlank(request.getDeviceCode())
				|| CheckTypeEnum.getNameByCode(request.getType()) == null) {
			throw new CheckedException("请选择设备及点检或巡检类型");
		}
		baseMapper.lockDevice(scope.tenant(), scope.factory(), request.getDeviceCode());
		access.requireDevices(scope, List.of(request.getDeviceCode()));
		List<Long> ids = bindingIds(request.getItemIdList());
		// 固定顺序锁定主档，批量绑定、重复提交及项目改型共用同一行锁。
		List<TpmCheckItemEntity> locked = items.selectList(new LambdaQueryWrapper<TpmCheckItemEntity>()
				.eq(TpmCheckItemEntity::getTenantId, scope.tenant())
				.eq(TpmCheckItemEntity::getFactoryCode, scope.factory())
				.eq(TpmCheckItemEntity::getType, request.getType())
				.in(TpmCheckItemEntity::getId, ids).orderByAsc(TpmCheckItemEntity::getId).last("FOR UPDATE"));
		if (locked.size() != ids.size()) {
			throw new CheckedException("部分项目已失效、类型已变更或不属于当前工厂，请重新选择");
		}
		Set<Long> existing = list(new LambdaQueryWrapper<TpmDeviceItemEntity>()
				.eq(TpmDeviceItemEntity::getDeviceCode, request.getDeviceCode())
				.in(TpmDeviceItemEntity::getItemId, ids)).stream().map(binding -> {
					if (!request.getType().equals(binding.getType())) {
						throw new CheckedException("设备绑定类型与项目主档不一致，请先核对配置");
					}
					return binding.getItemId();
				}).collect(Collectors.toSet());
		for (Long id : ids) {
			if (!existing.contains(id)) {
				TpmDeviceItemEntity binding = new TpmDeviceItemEntity();
				binding.setDeviceCode(request.getDeviceCode());
				binding.setType(request.getType());
				binding.setItemId(id);
				if (!save(binding)) {
					throw new CheckedException("设备项目绑定保存失败");
				}
			}
		}
		return true;
	}

	@Override
	@Transactional(rollbackFor = Exception.class)
	public boolean unbind(List<Long> ids) {
		var scope = access.current(true);
		List<Long> distinct = bindingIds(ids);
		if (baseMapper.deleteBindings(scope.tenant(), scope.factory(), distinct, null) != distinct.size()) {
			throw new CheckedException("部分绑定已变更或不属于当前工厂，解绑已取消");
		}
		return true;
	}

	/** 拒绝空选择，保留原始长整型主键并合并重复选择。 */
	private List<Long> bindingIds(List<Long> ids) {
		if (ids == null || ids.isEmpty() || ids.stream().anyMatch(id -> id == null || id <= 0)) {
			throw new CheckedException("请选择有效的项目记录");
		}
		return ids.stream().distinct().sorted().toList();
	}
}
