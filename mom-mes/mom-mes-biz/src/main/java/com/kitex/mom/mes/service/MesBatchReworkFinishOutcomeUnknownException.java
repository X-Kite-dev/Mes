package com.kitex.mom.mes.service;

/** 工装扣减可能已由 MDM 受理，须沿原完工动作核对本地事务与远端原账。 */
public class MesBatchReworkFinishOutcomeUnknownException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	/** 保留原异常用于核查，调用端按结果未知保留同一个动作号。 */
	public MesBatchReworkFinishOutcomeUnknownException(Throwable cause) {
		super("工装寿命结算结果待核，请按原动作查询或恢复批返工完工", cause);
	}
}
