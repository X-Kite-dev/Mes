package com.kitex.mom.mes.service.impl;

import cn.hutool.core.util.IdUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.dto.MesPieceCustody.Key;
import com.kitex.mom.mes.dto.MesReworkPiecePosting.Receipt;
import com.kitex.mom.mes.entity.MesTaskEntity;
import com.kitex.mom.mes.mapper.MesPiecePostingMapper;
import com.kitex.mom.mes.mapper.MesTaskMapper;
import com.kitex.mom.mes.service.MesApsSourceQuantityService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.SQLException;

/** 已签返工实物的车间过账。库存、原报工与原计划通知共用同一 MES 本地事务。 */
@Service
@RequiredArgsConstructor
public class MesPiecePostingService {

	private final MesActualFactoryAccessService access;
	private final MesProductionTaskLock production;
	private final MesPiecePostingMapper postings;
	private final MesTaskMapper tasks;
	private final MesApsSourceQuantityService plans;

	/** 查看原件当时的库存过账及当前计划通知状态。仅按实际组织、原请求和实物定位。 */
	@Transactional(readOnly = true)
	public Receipt read(long application, String request, String canonical) {
		var key = key(application, request, canonical, "read");
		return postings.receipt(key);
	}

	/** 现场复扫原件并登记一件判退。原号重送保留首次人员、时间和库存凭证。 */
	@Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
	public Receipt post(long application, String request, String canonical) {
		var key = key(application, request, canonical, "write");
		var prior = postings.receipt(key);
		if (prior != null) {
			return prior;
		}
		String code = postings.task(key);
		require(code != null, "当前工厂未找到与所扫码一致的原交接单");
		production.lock(code);
		prior = postings.receipt(key);
		if (prior != null) {
			return prior;
		}
		var matches = tasks.selectList(new LambdaQueryWrapper<MesTaskEntity>()
				.select(MesTaskEntity::getId, MesTaskEntity::getTenantId, MesTaskEntity::getFactoryCode,
						MesTaskEntity::getCode, MesTaskEntity::getResourceType, MesTaskEntity::getMatCode,
						MesTaskEntity::getPlanNo, MesTaskEntity::getApsBatchNo, MesTaskEntity::getNoticeNum)
				.eq(MesTaskEntity::getTenantId, key.tenantId()).eq(MesTaskEntity::getFactoryCode, key.factoryCode())
				.eq(MesTaskEntity::getCode, code).last("LIMIT 2 FOR UPDATE"));
		require(matches.size() == 1 && !"REWORK".equals(matches.get(0).getResourceType()), "未唯一找到本件原生产工单");
		var task = matches.get(0);
		try {
			require(postings.insert(key, task.getId(), IdUtil.getSnowflakeNextId(), SecurityUtils.getUser().getId()) == 1,
					"本件判退入账失败");
		}
		catch (DataAccessException failure) {
			if (failure.getMostSpecificCause() instanceof SQLException sql
					&& ("P0002".equals(sql.getSQLState()) || "P0455".equals(sql.getSQLState()))) {
				throw new CheckedException("签发、接件或报工与库存原件已变化，请查询原单后重试");
			}
			throw failure;
		}
		var saved = postings.receipt(key);
		require(saved != null && saved.planStatus() == null, "原报工已存在其他计划判退通知，请核对原单");
		plans.rejectPiece(task, Long.parseLong(saved.reportId()),
				saved.allocationId() == null ? null : Long.valueOf(saved.allocationId()), saved.issueNo());
		var confirmed = postings.receipt(key);
		require(confirmed != null && "PENDING".equals(confirmed.planStatus()), "未取得原计划回写通知，判退已回滚");
		return confirmed;
	}

	private Key key(long application, String request, String canonical, String mode) {
		String factory = access.require(mode);
		require(application > 0 && request != null && request.length() == 36
				&& canonical != null && !canonical.isBlank(), "缺少原申请或复扫的实物规范码");
		require(postings.installed() && postings.ready(), "单件返工过账尚未启用，请核对第 455 节");
		return new Key(TenantContextHolder.getTenantId(), factory, application, request, canonical.strip());
	}

	private static void require(boolean ok, String message) {
		if (!ok) {
			throw new CheckedException(message);
		}
	}
}
