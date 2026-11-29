package com.kitex.mom.tpm.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.tpm.entity.TpmCheckItemEntity;
import com.kitex.mom.tpm.entity.TpmDeviceItemEntity;
import com.kitex.mom.tpm.enums.CheckFailureActionEnum;
import com.kitex.mom.tpm.enums.CheckTypeEnum;
import com.kitex.mom.tpm.mapper.TpmCheckItemMapper;
import com.kitex.mom.tpm.mapper.TpmDeviceItemMapper;
import com.kitex.mom.tpm.service.TpmCheckItemService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/** 点巡检标准与设备绑定在同一事务中改型，已生成任务保留原判定标准。 */
@Service
@RequiredArgsConstructor
public class TpmCheckItemServiceImpl extends ServiceImpl<TpmCheckItemMapper, TpmCheckItemEntity>
		implements TpmCheckItemService {

	private final TpmInspectionAccess access;
	private final TpmDeviceItemMapper deviceItems;

	private LambdaQueryWrapper<TpmCheckItemEntity> scoped(TpmInspectionAccess.Scope scope) {
		return new LambdaQueryWrapper<TpmCheckItemEntity>()
				.eq(TpmCheckItemEntity::getTenantId, scope.tenant())
				.eq(TpmCheckItemEntity::getFactoryCode, scope.factory());
	}

	@Override
	public Page<TpmCheckItemEntity> pageItems(Page<TpmCheckItemEntity> page, TpmCheckItemEntity query) {
		return page(page, scoped(access.current(false))
				.like(StrUtil.isNotBlank(query.getCode()), TpmCheckItemEntity::getCode, query.getCode())
				.like(StrUtil.isNotBlank(query.getName()), TpmCheckItemEntity::getName, query.getName())
				.eq(StrUtil.isNotBlank(query.getType()), TpmCheckItemEntity::getType, query.getType())
				.orderByDesc(TpmCheckItemEntity::getCreateTime, TpmCheckItemEntity::getId));
	}

	@Override
	public TpmCheckItemEntity readItem(Long id) {
		return getOne(scoped(access.current(false)).eq(TpmCheckItemEntity::getId, id));
	}

	@Override
	public List<TpmCheckItemEntity> exportItems(TpmCheckItemEntity query, Long[] ids) {
		var scope = access.current(false);
		query.setTenantId(scope.tenant());
		query.setFactoryCode(scope.factory());
		return list(new LambdaQueryWrapper<>(query).in(ids != null && ids.length > 0,
				TpmCheckItemEntity::getId, (Object[]) ids));
	}

	@Override
	@Transactional(rollbackFor = Exception.class)
	public boolean maintain(TpmCheckItemEntity item, boolean create) {
		var scope = access.current(true);
		validateStandard(item);
		item.setFactoryCode(scope.factory());
		item.setTenantId(scope.tenant());
		if (!create) {
			if (item.getId() == null) {
				throw new CheckedException("请选择需要维护的点巡检项目");
			}
			lockItems(scope, List.of(item.getId()));
		}
		if (count(scoped(scope).eq(TpmCheckItemEntity::getCode, item.getCode())
				.ne(!create, TpmCheckItemEntity::getId, item.getId())) > 0) {
			throw new CheckedException("当前工厂已存在相同的项目编码");
		}
		if (create) {
			item.setId(null);
			return save(item);
		}
		if (!updateById(item)) {
			throw new CheckedException("点巡检标准已变更，请重新读取");
		}
		deviceItems.update(null, new LambdaUpdateWrapper<TpmDeviceItemEntity>()
				.eq(TpmDeviceItemEntity::getItemId, item.getId())
				.set(TpmDeviceItemEntity::getType, item.getType()));
		return true;
	}

	@Override
	@Transactional(rollbackFor = Exception.class)
	public Boolean removeItemById(List<Long> ids) {
		var scope = access.current(true);
		if (ids == null || ids.isEmpty() || ids.stream().anyMatch(id -> id == null || id <= 0)) {
			throw new CheckedException("请选择需要删除的点巡检项目");
		}
		List<Long> distinct = ids.stream().distinct().toList();
		lockItems(scope, distinct);
		List<TpmDeviceItemEntity> bound = deviceItems.selectList(new LambdaQueryWrapper<TpmDeviceItemEntity>()
				.in(TpmDeviceItemEntity::getItemId, distinct));
		if (!bound.isEmpty()) {
			String devices = String.join("、", bound.stream().map(TpmDeviceItemEntity::getDeviceCode).distinct().toList());
			throw new CheckedException("请先在设备台账解绑所选项目：" + devices);
		}
		return removeByIds(distinct);
	}

	/** 与设备绑定共用主档行锁，避免刚核实无引用就有另一事务新增绑定。 */
	private void lockItems(TpmInspectionAccess.Scope scope, List<Long> ids) {
		if (list(scoped(scope).in(TpmCheckItemEntity::getId, ids)
				.orderByAsc(TpmCheckItemEntity::getId).last("FOR UPDATE")).size() != ids.size()) {
			throw new CheckedException("项目已失效或不属于当前工厂");
		}
	}

	/** 项目须能被现场按编码识别，封锁与维修必须有明确处置指引。 */
	private void validateStandard(TpmCheckItemEntity item) {
		if (item == null || StrUtil.isBlank(item.getCode()) || CheckTypeEnum.getNameByCode(item.getType()) == null) {
			throw new CheckedException("请填写项目编码并选择点检或巡检类型");
		}
		item.setCode(item.getCode().trim());
		if (StrUtil.isBlank(item.getFailureAction())) {
			item.setFailureAction(CheckFailureActionEnum.WARN.getCode());
		}
		if (!CheckFailureActionEnum.supports(item.getFailureAction())) {
			throw new CheckedException("不合格处置仅支持 WARN、BLOCK 或 REPAIR");
		}
		if (item.getDefaultRecoveryMinutes() != null && item.getDefaultRecoveryMinutes() <= 0) {
			throw new CheckedException("默认预计恢复分钟数必须大于 0");
		}
		if (CheckFailureActionEnum.WARN.getCode().equals(item.getFailureAction())) {
			item.setDefaultRecoveryMinutes(null);
		} else if (StrUtil.isBlank(item.getFailureGuidance())) {
			throw new CheckedException("封锁生产或转维修的项目必须填写处置指引");
		}
	}
}
