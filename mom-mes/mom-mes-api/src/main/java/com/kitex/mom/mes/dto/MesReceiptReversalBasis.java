package com.kitex.mom.mes.dto;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.TreeMap;

/** 供 WMS 与 MES 核对同一张成品通知的实物红冲。仅传比较摘要，原单权限沿各自查询。 */
public final class MesReceiptReversalBasis {

	/** 超出即时核账范围时保留已有数量和来源区间。 */
	public static final int MAX_EVENTS = 256;

	private MesReceiptReversalBasis() {
	}

	/**
	 * 同一笔实物红冲的原事件。
	 * @param correctionId 原 WMS 红冲主键
	 * @param eventId 该红冲的永久投递事件号
	 * @param fingerprint 冻结红冲事件载荷的摘要
	 * @param quantity 本事件红冲的正向数量，使用原成品基本单位
	 */
	public record Event(Long correctionId, String eventId, String fingerprint, BigDecimal quantity) {
	}

	/**
	 * 将同一通知的已核红冲集合按主键排序。只有事件唯一且原量合计核平时才返回摘要。
	 * @param events 同一组织与原通知的完整事件集合
	 * @param expectedTotal 本域已核实的实际红冲合计
	 * @return SHA-256 文本，原件不全或合计不符时为空
	 */
	public static String fingerprint(List<Event> events, BigDecimal expectedTotal) {
		if (events.isEmpty() || events.size() > MAX_EVENTS || expectedTotal == null || expectedTotal.signum() <= 0) {
			return null;
		}
		var ordered = new TreeMap<Long, Event>();
		BigDecimal total = BigDecimal.ZERO;
		for (var event : events) {
			if (event.correctionId() == null || event.correctionId() <= 0
					|| !("WMS-FG-REVERSE:" + event.correctionId()).equals(event.eventId())
					|| event.fingerprint() == null || !event.fingerprint().matches("[0-9a-f]{64}")
					|| event.quantity() == null || event.quantity().signum() <= 0
					|| ordered.putIfAbsent(event.correctionId(), event) != null) {
				return null;
			}
			total = total.add(event.quantity());
		}
		if (total.compareTo(expectedTotal) != 0) {
			return null;
		}
		var contents = new StringBuilder("MOM_FG_RECEIPT_REVERSAL_V1\n");
		for (var event : ordered.values()) {
			contents.append(event.eventId()).append('\t').append(event.fingerprint()).append('\t')
					.append(event.quantity().stripTrailingZeros().toPlainString()).append('\n');
		}
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
					.digest(contents.toString().getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException unavailable) {
			throw new IllegalStateException("当前运行环境缺少 SHA-256", unavailable);
		}
	}
}
