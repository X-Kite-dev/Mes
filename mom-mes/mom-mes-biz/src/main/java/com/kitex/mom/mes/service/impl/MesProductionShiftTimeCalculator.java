package com.kitex.mom.mes.service.impl;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.mdm.dto.MdmShiftOccurrence;
import com.kitex.mom.mes.dto.MesProductionShiftTimeDTO;
import com.kitex.mom.mes.dto.MesProductionShiftTimeDTO.Bucket;
import com.kitex.mom.mes.dto.MesProductionShiftTimeDTO.Slice;
import com.kitex.mom.mes.dto.MesProductionTimeDTO.Detail;
import com.kitex.mom.mes.dto.MesProductionTimeDTO.Query;
import com.kitex.mom.mes.service.impl.MesProductionShiftCalendar.Source;
import com.kitex.mom.mes.service.impl.MesProductionShiftCalendar.Window;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** 将完整的原生产区间拆到互斥班次边界，沿原工时规则分别对派工、人员和实物求并集。 */
final class MesProductionShiftTimeCalculator {

	private static final int MAX_SLICES = 100000;
	private static final Identity MISSING = pending("NO_WINDOW", "没有可核的班次窗口");
	private static final Identity OVERLAP = pending("OVERLAP", "同一时间有多个可用班次窗口");
	private static final Identity BAD_FROZEN = pending("BAD_FROZEN", "原接班班次凭证冲突或不可核验");
	private static final Identity INVALID = pending("INVALID_TIME", "原工时来源不可计入");

	/** 同一原范围的完整班次汇总及详情分页。 */
	record Allocation(List<Bucket> buckets, List<Slice> details, int detailTotal) {
	}

	/** 所选期间的班次身份及使用同一归集规则裁出的原区间。 */
	record SelectedBucket(String key, String source, MdmShiftOccurrence occurrence, String reason, List<Detail> rows) {
	}

	private record Identity(String key, String source, MdmShiftOccurrence occurrence, String reason) {
	}

	private record Band(LocalDateTime start, LocalDateTime end, Identity identity) {
	}

	private record Edge(Window window, boolean opens) {
	}

	/**
	 * 按窗口先切割再分页。每个有效时间点只进入一个班次桶；未知归属仍保留原工时及证据。
	 *
	 * @param query 验证后的原工时查询，含与班次无关的原派工筛选
	 * @param windows 实际接班窗口和带来源标识的现行参考
	 * @param details 完整已裁至查询范围的原工时区间
	 * @param bucketKey 可选的班次桶键
	 * @param clock 原统计计算器，复用工时分类和资源去重
	 * @return 未截断的班次归集及指定分页
	 */
	Allocation allocate(Query query, List<Window> windows, List<Detail> details, String bucketKey,
			MesProductionTimeCalculator clock) {
		List<Band> bands = bands(query.getStartTime(), query.getEndTime(), windows);
		return page(partition(bands, details), query, bucketKey, clock);
	}

	/**
	 * 复用实际班次窗口及待核分组切割人员来源。没有申报的班次仍可查询，过期分组键要求重选。
	 */
	SelectedBucket select(Query query, List<Window> windows, List<Detail> details, String key) {
		List<Band> bands = bands(query.getStartTime(), query.getEndTime(), windows);
		Identity selected = INVALID.key().equals(key) ? INVALID : bands.stream()
				.map(Band::identity)
				.filter(identity -> identity.key().equals(key))
				.findFirst()
				.orElseThrow(() -> new CheckedException("已选班次或待核分组发生变化，请刷新汇总后重新选择"));
		List<Detail> rows = partition(bands, details).getOrDefault(selected, List.of());
		return new SelectedBucket(selected.key(), selected.source(), selected.occurrence(), selected.reason(), rows);
	}

	/** 完整裁剪后按互斥班次归集，分页和人员视图都使用该分段。 */
	private Map<Identity, List<Detail>> partition(List<Band> bands, List<Detail> details) {
		Map<Identity, List<Detail>> grouped = new LinkedHashMap<>();
		int count = 0;
		for (Detail row : details) {
			if (!row.isIncluded()) {
				grouped.computeIfAbsent(INVALID, ignored -> new ArrayList<>()).add(row);
				count = countSlice(count);
				continue;
			}
			for (int i = bandAt(bands, row.getWindowStart()); i < bands.size(); i++) {
				Band band = bands.get(i);
				boolean zero = row.getWindowStart().equals(row.getWindowEnd());
				if (!band.start().isBefore(row.getWindowEnd()) && !zero) {
					break;
				}
				Detail piece = slice(row, band);
				grouped.computeIfAbsent(band.identity(), ignored -> new ArrayList<>()).add(piece);
				count = countSlice(count);
				if (!band.end().isBefore(row.getWindowEnd())) {
					break;
				}
			}
		}
		return grouped;
	}

	/** 按班次开始及待核原因整理分组，同一原记录允许出现在多个班次详情。 */
	private Allocation page(Map<Identity, List<Detail>> grouped, Query query, String key,
			MesProductionTimeCalculator clock) {
		List<Bucket> buckets = new ArrayList<>();
		List<Slice> visible = new ArrayList<>();
		long from = (long) (query.getDetailPage() - 1) * query.getDetailSize();
		int matching = 0;
		boolean knownKey = key == null;
		List<Identity> sorted = grouped.keySet().stream().sorted((left, right) -> {
			if (left.occurrence() != null && right.occurrence() != null) {
				int order = left.occurrence().windowStart().compareTo(right.occurrence().windowStart());
				return order == 0 ? left.key().compareTo(right.key()) : order;
			}
			if (left.occurrence() == null && right.occurrence() == null) {
				return left.key().compareTo(right.key());
			}
			return left.occurrence() == null ? 1 : -1;
		}).toList();
		for (Identity identity : sorted) {
			var rows = grouped.get(identity);
			var shift = identity.occurrence();
			buckets.add(new Bucket(identity.key(), identity.source(), shift == null ? null : shift.shiftDate(),
					shift == null ? null : shift.shiftCode(), shift == null ? null : shift.shiftName(),
					shift == null ? null : MesProductionShiftTimeDTO.timeText(shift.windowStart()),
					shift == null ? null : MesProductionShiftTimeDTO.timeText(shift.windowEnd()),
					identity.reason(), clock.summarize(rows)));
			if (key != null && !key.equals(identity.key())) {
				continue;
			}
			knownKey = true;
			for (Detail row : rows) {
				if (matching >= from && visible.size() < query.getDetailSize()) {
					visible.add(new Slice(identity.key(), row.getFact(),
							MesProductionShiftTimeDTO.timeText(row.getFact().getStartTime()),
							MesProductionShiftTimeDTO.timeText(row.getFact().getEndTime()),
							MesProductionShiftTimeDTO.timeText(row.getWindowStart()),
							MesProductionShiftTimeDTO.timeText(row.getWindowEnd()),
							row.getSeconds(), row.isIncluded(), row.isOngoing(), row.getIssue()));
				}
				matching++;
			}
		}
		if (!knownKey) {
			throw new CheckedException("已选班次或待核分组发生变化，请刷新汇总后重新选择");
		}
		return new Allocation(List.copyOf(buckets), List.copyOf(visible), matching);
	}

	/** 起点包含、终点排除。保持一条完整、互斥且无空白的时间轴。 */
	private List<Band> bands(LocalDateTime start, LocalDateTime end, List<Window> windows) {
		var edges = new TreeMap<LocalDateTime, List<Edge>>();
		edges.put(start, new ArrayList<>());
		edges.put(end, new ArrayList<>());
		for (Window window : windows) {
			if (window.start() == null || window.end() == null || !window.start().isBefore(window.end())) {
				continue;
			}
			LocalDateTime lo = later(start, window.start());
			LocalDateTime hi = earlier(end, window.end());
			if (lo.isBefore(hi)) {
				edges.computeIfAbsent(lo, ignored -> new ArrayList<>()).add(new Edge(window, true));
				edges.computeIfAbsent(hi, ignored -> new ArrayList<>()).add(new Edge(window, false));
			}
		}
		List<Band> result = new ArrayList<>();
		var active = new EnumMap<Source, Set<Window>>(Source.class);
		for (Source source : Source.values()) {
			active.put(source, new HashSet<>());
		}
		LocalDateTime previous = start;
		for (var event : edges.entrySet()) {
			LocalDateTime current = event.getKey();
			if (previous.isBefore(current)) {
				addBand(result, previous, current, resolve(active));
			}
			for (Edge edge : event.getValue()) {
				Set<Window> entries = active.get(edge.window().source());
				if (edge.opens()) {
					entries.add(edge.window());
				} else {
					entries.remove(edge.window());
				}
			}
			previous = current;
		}
		return result;
	}

	/** 已接班事实优先。存在正式冲突时保留待核，避免用现行班历覆盖。 */
	private Identity resolve(Map<Source, Set<Window>> active) {
		if (!active.get(Source.UNVERIFIED).isEmpty()) {
			return BAD_FROZEN;
		}
		Set<Window> candidates = active.get(Source.FROZEN_HANDOVER);
		if (candidates.isEmpty()) {
			candidates = active.get(Source.CALENDAR_REFERENCE);
		}
		if (candidates.size() > 1) {
			return OVERLAP;
		}
		if (candidates.isEmpty()) {
			return MISSING;
		}
		Window window = candidates.iterator().next();
		MdmShiftOccurrence shift = window.occurrence();
		String source = window.source().name();
		return new Identity(source + ":" + shift.ruleId() + ":" + shift.shiftDate(), source, shift, null);
	}

	private void addBand(List<Band> result, LocalDateTime start, LocalDateTime end, Identity identity) {
		int last = result.size() - 1;
		if (last >= 0 && result.get(last).identity().equals(identity)) {
			Band existing = result.get(last);
			result.set(last, new Band(existing.start(), end, identity));
		} else {
			result.add(new Band(start, end, identity));
		}
	}

	/** 查找首个结束时刻严格晚于来源起点的区间，避免逐条遍历整年班历。 */
	private int bandAt(List<Band> bands, LocalDateTime point) {
		int left = 0;
		int right = bands.size();
		while (left < right) {
			int middle = (left + right) >>> 1;
			if (bands.get(middle).end().isAfter(point)) {
				right = middle;
			} else {
				left = middle + 1;
			}
		}
		return left;
	}

	private Detail slice(Detail row, Band band) {
		LocalDateTime lo = later(row.getWindowStart(), band.start());
		LocalDateTime hi = earlier(row.getWindowEnd(), band.end());
		String issue = row.getIssue();
		if (band.identity().reason() != null) {
			issue = issue == null ? band.identity().reason() : band.identity().reason() + "，" + issue;
		}
		return new Detail().setFact(row.getFact()).setWindowStart(lo).setWindowEnd(hi)
				.setSeconds(MesProductionTimeCalculator.intervalSeconds(lo, hi)).setIncluded(true)
				.setOngoing(row.isOngoing()).setIssue(issue);
	}

	private int countSlice(int count) {
		if (count >= MAX_SLICES) {
			throw new CheckedException("工时分段超过100000条，请缩小期间或限定工单范围");
		}
		return count + 1;
	}

	private static Identity pending(String key, String reason) {
		return new Identity("UNASSIGNED:" + key, "UNASSIGNED", null, reason);
	}

	private static LocalDateTime earlier(LocalDateTime left, LocalDateTime right) {
		return left.isBefore(right) ? left : right;
	}

	private static LocalDateTime later(LocalDateTime left, LocalDateTime right) {
		return left.isAfter(right) ? left : right;
	}
}
