package com.kitex.mom.mes.task;

import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantBroker;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.mapper.MesOutsourceTerminalPlanStore;
import com.kitex.mom.mes.mapper.MesOutsourceTerminalPlanStore.Candidate;
import com.kitex.mom.mes.service.impl.MesOutsourceTerminalPlanWorker;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** 复用现有 PLAN 完工投递调度，按每份委外原件恢复实际租户与工厂。 */
@Component
@RequiredArgsConstructor
@Slf4j
public class MesOutsourceTerminalPlanDispatch {

	private final MesOutsourceTerminalPlanStore store;
	private final MesOutsourceTerminalPlanWorker worker;

	/** 按到期顺序投递。单张工单待确认不会阻塞其他工单或改写普通完工通知。 */
	public int dispatch() {
		int received = 0;
		for (var candidate : store.due()) {
			try {
				if (process(candidate)) {
					received++;
				}
			} catch (RuntimeException failure) {
				log.warn("委外末序计划投递进度未保存，原过账事件={}，错误={}",
						candidate.eventId(), failure.getClass().getSimpleName());
			}
		}
		return received;
	}

	private boolean process(Candidate candidate) {
		Long beforeTenant = TenantContextHolder.getTenantId();
		boolean beforeTenantSkip = TenantContextHolder.getTenantSkip();
		String beforeFactory = FactoryContextHolder.getFactoryCode();
		boolean beforeFactorySkip = Boolean.TRUE.equals(FactoryContextHolder.getFactorySkip());
		try {
			TenantContextHolder.clear();
			FactoryContextHolder.clear();
			return TenantBroker.applyAs(candidate.tenantId(), ignored -> {
				FactoryContextHolder.setFactoryCode(candidate.factoryCode());
				try {
					return worker.prepare(candidate) && worker.deliver(candidate);
				} catch (RuntimeException failure) {
					worker.retry(candidate, failure);
					return false;
				}
			});
		} finally {
			TenantContextHolder.clear();
			FactoryContextHolder.clear();
			TenantContextHolder.setTenantId(beforeTenant);
			if (beforeTenantSkip) {
				TenantContextHolder.setTenantSkip();
			}
			FactoryContextHolder.setFactoryCode(beforeFactory);
			if (beforeFactorySkip) {
				FactoryContextHolder.setFactorySkip();
			}
		}
	}
}
