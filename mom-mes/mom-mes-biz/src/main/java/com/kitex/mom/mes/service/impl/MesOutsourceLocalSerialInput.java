package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.entity.MesTaskReportEntity;
import com.kitex.mom.mes.enums.ReportModeEnum;
import com.kitex.mom.mes.mapper.MesOutsourceLocalSerialMapper;
import com.kitex.mom.mes.mapper.MesOutsourceLocalSerialMapper.Input;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Objects;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/** 连接原生单件报工和同一实物的后续真实转运签收，保留原报工号与原审批事务。 */
@Component
@RequiredArgsConstructor
public class MesOutsourceLocalSerialInput {

	static final String AWAIT_RECEIPT = "请先从原在制转运单扫描此件并签收到本派工的实际工位";
	private static final Input ORDINARY = new Input(false, null, null, null);

	private final MesOutsourceLocalSerialMapper store;

	/** 从本人派工已经解析的规范单件码检查原件，普通单件和数量模式沿各自原入口。 */
	Input read(MesTaskArrangeEntity arrange, ReportModeEnum mode, String canonical) {
		if ((mode != ReportModeEnum.ONE_CODE && mode != ReportModeEnum.PACKAGE_ONE_CODE)
				|| canonical == null || canonical.isBlank() || !store.installed()) {
			return ORDINARY;
		}
		return store.input(arrange, canonical);
	}

	/** 已签收的原件恰好实耗一件。批准上序重走仍按原轮次核查。 */
	Input prepare(MesTaskArrangeEntity arrange, ReportModeEnum mode, String canonical, BigDecimal requested,
			boolean approvedReturn) {
		if (approvedReturn) {
			return ORDINARY;
		}
		var input = read(arrange, mode, canonical);
		if (input.required()) {
			require(input.stockId() != null, AWAIT_RECEIPT);
			require(requested != null && requested.compareTo(BigDecimal.ONE) == 0, "逐件接续每次须办理完整一件");
		}
		return input;
	}

	/** 实物扣减插在原报告保存后和实际产出入库前，由数据库锁住原转运及库存核验。 */
	@Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
	public void consume(Input input, MesTaskArrangeEntity arrange, long reportId, String kind) {
		if (!input.required()) {
			return;
		}
		var actor = SecurityUtils.getUser();
		require(actor != null, "委外单件接续须有实际实名操作人");
		require(store.consume(arrange, kind, reportId, input.stockId(), IdWorker.getId(), actor.getId(), actor.getUsername()),
				"本次单件原库存耗用失败，整笔报工回滚");
	}

	/** 逆向仅按整件办理，历史普通报工保留既有合同。 */
	boolean hasGoodUse(MesTaskReportEntity report) {
		return store.installed() && store.hasGoodUse(report);
	}

	/** 实际产出冲回后，沿原异岗批准子请求归还同一签收行。 */
	@Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
	public void restoreGood(MesTaskReportEntity report, String childRequest) {
		if (!hasGoodUse(report)) {
			return;
		}
		var authority = MesReportReverseExecutionAuthority.requireCurrent();
		var scope = authority.scopes.get(report.getId());
		require(scope != null && Objects.equals(scope.getChildReverseRequestId(), childRequest),
				"单件接续未包含在本次异岗批准的原报工冲销范围内");
		require(store.restore(report, authority.requestId, childRequest, IdWorker.getId(), authority.reviewerId,
				authority.reviewerCode), "单件原签收库存恢复失败，整笔冲销回滚");
	}
}
