package com.kitex.mom.mes.service.impl;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.dto.MesPieceCustody;
import com.kitex.mom.mes.mapper.MesPieceCustodyMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.SQLException;

/** 车间凭原申请复扫单件后保管或退回。实物仍处于原待判库存，不增加报工或放行量。 */
@Service
@RequiredArgsConstructor
public class MesPieceCustodyService {

	private final MesActualFactoryAccessService access;
	private final MesPieceCustodyMapper custody;
	private final MesInspectionTaskReportService reports;

	/** 只按本厂及原申请读回，尚未接件时返回空。 */
	@Transactional(readOnly = true)
	public MesPieceCustody.Receipt read(MesPieceCustody.Key key) {
		requireScope(key, "read");
		return custody.receipt(key);
	}

	/** 首次交接在同一库存快照重算原件，再登记保管。原号重试返回首次事实。 */
	@Transactional(isolation = Isolation.REPEATABLE_READ, rollbackFor = Exception.class)
	public MesPieceCustody.Receipt receive(MesPieceCustody.Delivery delivery) {
		require(delivery != null, "缺少返工交接原件");
		var key = delivery.key();
		requireScope(key, "write");
		var old = custody.receipt(key);
		if (old != null) {
			return old;
		}
		require(custody.ready(), "车间保管保护不完整，请核对数据库第 453 节");
		var actual = reports.reworkStock(delivery.query());
		require(actual.source().equals(delivery.proof()) && actual.stock().equals(delivery.stock())
				&& key.canonical().equals(actual.source().canonicalIdentifier()), "原报工、计划或实物库存已变化，请回查质检申请");
		require(custody.receive(key, Long.parseLong(actual.source().reportId()), Long.parseLong(actual.stock().id()),
				actual.source().issueNo(), SecurityUtils.getUser().getId()) == 1, "接件未登记，请查询原申请");
		return original(key);
	}

	/** 现场复扫原单件后退回；重送同一退件保留第一次退回人和时间。 */
	@Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
	public MesPieceCustody.Receipt giveBack(MesPieceCustody.Key key) {
		requireScope(key, "write");
		var old = original(key);
		if (old.returnedAt() == null) {
			require(custody.ready(), "车间保管保护不完整，请核对数据库第 453 节");
			try {
				custody.giveBack(key, SecurityUtils.getUser().getId());
			}
			catch (DataIntegrityViolationException failure) {
				if (failure.getMostSpecificCause() instanceof SQLException sql && "23503".equals(sql.getSQLState())
						&& sql.getMessage() != null && sql.getMessage().contains("fk_signed_piece_custody_454")) {
					throw new CheckedException("质检已签发本件返工指令，请先核对指令再退回");
				}
				throw failure;
			}
			old = original(key);
			require(old.returnedAt() != null, "原件仍由车间保管，请查询原交接单");
		}
		return old;
	}

	private MesPieceCustody.Receipt original(MesPieceCustody.Key key) {
		var row = custody.receipt(key);
		require(row != null, "本申请尚无车间接件凭证");
		return row;
	}

	private void requireScope(MesPieceCustody.Key key, String permission) {
		String factory = access.require(permission);
		require(key != null && key.applicationId() != null && key.applicationId() > 0 && key.canonical() != null
				&& factory.equals(key.factoryCode()) && key.tenantId() != null
				&& key.tenantId().equals(TenantContextHolder.getTenantId()), "原质检申请的实物或组织不符");
		require(custody.installed(), "请先安装数据库升级第 453 节");
	}

	private static void require(boolean condition, String message) {
		if (!condition) {
			throw new CheckedException(message);
		}
	}
}
