package com.kitex.mom.plan.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.plan.dto.PlnApsInboundFeedbackDTO;
import com.kitex.mom.plan.dto.PlnApsMesDispatchDTO;
import com.kitex.mom.plan.service.PlnApsDispatchService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/** 复用原发布与下达的归属核验，从同一数据库读取实际 PLAN 成品回写。 */
@Service
@RequiredArgsConstructor
public class PlnApsInboundFeedbackService {

	private final PlnApsDispatchService dispatchService;
	private final NamedParameterJdbcTemplate db;
	private final ObjectMapper json;

	/**
	 * 仅查询原发布已确认接单的一项来源。工单范围从原下达回执取得。
	 * @param outboxId 已确认的原 MES 下达单主键
	 * @param issueId 要核对的原来源计划主键
	 * @return 当前已授权租户和工厂的一致性回写快照
	 */
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public PlnApsInboundFeedbackDTO read(Long outboxId, Long issueId) {
		if (outboxId == null || outboxId <= 0 || issueId == null || issueId <= 0) {
			throw new CheckedException("请从正式 APS 发布原单选择来源计划");
		}
		var original = dispatchService.readOriginal(null, outboxId);
		var origin = original.origin();
		var dispatch = original.dispatch();
		String issueKey = issueId.toString();
		if (origin.publishRequestId() == null || origin.publishRequestId().isBlank() || dispatch.getPlannedSources() == null) {
			throw new CheckedException("下达单缺少可核验的正式发布或原计划数量");
		}
		var sources = dispatch.getPlannedSources().stream().filter(row -> issueKey.equals(row.issueId())).toList();
		if (sources.size() != 1) {
			throw new CheckedException("所选来源未唯一归属此发布单");
		}
		var source = sources.get(0);
		var items = dispatch.getReceipts().stream().filter(item -> includesSource(item, issueKey)).toList();
		if (items.size() != 1 || !"SUCCEEDED".equals(items.get(0).getStatus())) {
			throw new CheckedException("此来源的原下达单元尚无完整接单回执");
		}
		var accepted = items.get(0).getMesOrders();
		if (accepted == null || accepted.isEmpty() || accepted.size() > 200) {
			throw new CheckedException("原接单范围缺失或超过 200 张工单");
		}
		var keys = accepted.stream().map(PlnApsMesDispatchDTO.MesOrderReceipt::getTaskId).toList();
		if (keys.stream().anyMatch(key -> key == null || !key.matches("[1-9]\\d{0,18}"))
				|| keys.stream().distinct().count() != keys.size()) {
			throw new CheckedException("原接单工单主键缺失或重复");
		}
		if (!Boolean.TRUE.equals(db.queryForObject("""
				SELECT coalesce(has_function_privilege(
				    to_regprocedure('mom_plan.aps_inbound_feedback_555(bigint,text,bigint,text,text,bigint[])'), 'EXECUTE'), false)
				""", new MapSqlParameterSource(), Boolean.class))) {
			throw new CheckedException("PLAN 回写取证未就绪，请核对累计升级第 555 节和实际运行角色");
		}
		var params = new MapSqlParameterSource("tenant", Long.valueOf(origin.tenantId()))
				.addValue("factory", origin.factoryCode())
				.addValue("issue", issueId)
				.addValue("issueNo", source.issueNo())
				.addValue("product", source.productCode())
				.addValue("tasks", String.join(",", keys));
		var orders = db.query("""
				SELECT task_id,task_code,batch_no,allocated,mes_net,confirmed_net,waiting,unresolved,event_count,recent_events
				FROM mom_plan.aps_inbound_feedback_555(:tenant,:factory,:issue,:issueNo,:product,string_to_array(:tasks,',')::bigint[])
				""", params, (row, index) -> new PlnApsInboundFeedbackDTO.Order(row.getString("task_id"),
				row.getString("task_code"), row.getString("batch_no"), row.getString("allocated"), row.getString("mes_net"),
				row.getString("confirmed_net"), row.getInt("waiting"), row.getInt("unresolved"), row.getInt("event_count"),
				events(row.getString("recent_events"))));
		var expected = accepted.stream().collect(Collectors.toMap(PlnApsMesDispatchDTO.MesOrderReceipt::getTaskId, order -> order));
		BigDecimal covered = BigDecimal.ZERO;
		for (var order : orders) {
			var receipt = expected.get(order.taskId());
			if (receipt == null || !Objects.equals(receipt.getTaskCode(), order.taskCode())
					|| !Objects.equals(emptyToNull(receipt.getApsBatchNo()), order.batchNo())) {
				throw new CheckedException("PLAN 回写取证与原接单工单或 APS 批次不一致");
			}
			covered = covered.add(new BigDecimal(order.allocated()));
		}
		// 合批与拆批都必须覆盖此来源在正式发布中冻结的完整额度。
		if (covered.signum() <= 0 || covered.compareTo(new BigDecimal(source.quantity())) != 0) {
			throw new CheckedException("PLAN 回写取证尚未覆盖所选来源的完整发布数量");
		}
		return new PlnApsInboundFeedbackDTO(origin.outboxId(), origin.publishRequestId(), issueKey, source.issueNo(),
				source.productCode(), origin.tenantId(), origin.factoryCode(), List.copyOf(orders));
	}

	private static boolean includesSource(PlnApsMesDispatchDTO.ItemReceipt item, String issueId) {
		return item.getIssueIds() == null || item.getIssueIds().isEmpty()
				? issueId.equals(item.getIssueId()) : item.getIssueIds().contains(issueId);
	}

	private static String emptyToNull(String value) {
		return value == null || value.isBlank() ? null : value;
	}

	/** 保持数据库所核对的原号码和十进制数量文本。 */
	private List<PlnApsInboundFeedbackDTO.Event> events(String value) {
		try {
			return json.readValue(value, new TypeReference<>() { });
		} catch (JsonProcessingException failure) {
			throw new CheckedException("PLAN 原回写明细无法读取", failure);
		}
	}
}
