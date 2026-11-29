package com.kitex.mom.mes.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 后台生产写锁：实际组织→同V1根互斥→准入冻结；不伪造登录身份。
 */
@Service
@RequiredArgsConstructor
public class MesProductionTaskLock {
    private final MesProductionTaskMutex mutex;
    private final MesInspectionRevisionHold holds;

    static String key(Long tenant, String factory, String code) {
        return MesProductionTaskMutex.key(tenant, factory, code);
    }

    /** 检验消费与生产共用根互斥；返回值限定保全期间唯一允许确认的退回申请。 */
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public Long lockForInspectionApplication(String code, Long record) {
        mutex.lock(code);
        return holds.authorizeApplication(code, record);
    }

    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public void lock(String code) {
        mutex.lock(code);
        holds.requireOpen(code);
    }
}
