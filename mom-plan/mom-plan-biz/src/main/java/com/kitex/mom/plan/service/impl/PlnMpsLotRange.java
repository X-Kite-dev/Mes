package com.kitex.mom.plan.service.impl;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;

/**
 * 单个 MPS 来源的可执行批量区间。所有分配在基本单位步长的整数格点上求解，
 * 每个日期、产线的余量各自取整，剩余的半件产能不能跨日拼成一件。
 */
final class PlnMpsLotRange {

	private static final int MAX_BUCKETS = 500;

	private final BigDecimal step;
	private final BigInteger minimum;
	private final BigInteger maximum;
	private final BigInteger economic;

	PlnMpsLotRange(BigDecimal step, BigDecimal lower, BigDecimal upper, BigDecimal preferred) {
		this.step = step;
		this.minimum = units(lower, RoundingMode.CEILING);
		this.maximum = units(upper, RoundingMode.FLOOR);
		this.economic = units(preferred, RoundingMode.HALF_UP).max(minimum).min(maximum);
	}

	/** 给出来源总量的不可拆原因；返回空表示存在守恒解，仍须校验具体时段的产能。 */
	String infeasible(BigDecimal quantity) {
		if (maximum.compareTo(minimum) < 0) {
			return "批量上下限之间没有符合步长 " + text(step) + " 的可执行批量";
		}
		if (quantity.remainder(step).signum() != 0) {
			return "数量 " + text(quantity) + " 无法按步长 " + text(step) + " 完整分配";
		}
		BigInteger total = units(quantity, RoundingMode.UNNECESSARY);
		BigInteger least = ceiling(total, maximum);
		if (least.compareTo(total.divide(minimum)) > 0) {
			return "数量 " + text(quantity) + " 无法按单批 " + text(amount(minimum)) + " 至 "
					+ text(amount(maximum)) + "、步长 " + text(step) + " 守恒拆分";
		}
		if (least.compareTo(BigInteger.valueOf(MAX_BUCKETS)) > 0) {
			return "需求至少需要 " + least + " 个时间桶，单版本上限为 " + MAX_BUCKETS;
		}
		return null;
	}

	/** 手工拆桶固定为两批，尽量均分；奇数整件的尾件留给第二桶，两个桶都须满足正式上下限。 */
	List<BigDecimal> splitPair(BigDecimal quantity) {
		if (quantity.remainder(step).signum() != 0) {
			return List.of();
		}
		BigInteger total = units(quantity, RoundingMode.UNNECESSARY);
		BigInteger lower = minimum.max(total.subtract(maximum));
		BigInteger upper = maximum.min(total.subtract(minimum));
		if (lower.compareTo(upper) > 0) {
			return List.of();
		}
		BigInteger first = total.divide(BigInteger.TWO).max(lower).min(upper);
		return List.of(amount(first), amount(total.subtract(first)));
	}

	/** 将已核准可拆的总量按经济批量就近分批；每次取量均给余下各批保留合法数量。 */
	List<BigDecimal> split(BigDecimal quantity) {
		BigInteger total = units(quantity, RoundingMode.UNNECESSARY);
		BigInteger preferred = unitsForEconomic(total);
		int count = preferred.max(ceiling(total, maximum)).min(total.divide(minimum))
				.min(BigInteger.valueOf(MAX_BUCKETS)).intValueExact();
		return batches(total, count);
	}

	/**
	 * 按日期和合格产线顺序给一个来源装载。容量以基本单位传入，可分配批次数受版本剩余桶数限制。
	 * 优先装满较早时段；若该选择导致整单排不下，再比较各时段增加一批所能提供的真实容量。
	 * 即使整个窗口不足，返回的部分建议也只包含合法批次，由调用方显示未分配量并禁止应用。
	 */
	List<List<BigDecimal>> allocate(BigDecimal quantity, List<BigDecimal> capacities, int limit) {
		BigInteger total = units(quantity, RoundingMode.UNNECESSARY);
		List<BigInteger> ceilings = capacities.stream().map(value -> units(value, RoundingMode.FLOOR)).toList();
		int budget = Math.min(limit, total.divide(minimum).min(BigInteger.valueOf(MAX_BUCKETS)).intValueExact());
		int[] counts = new int[ceilings.size()];
		BigInteger[] assigned = new BigInteger[counts.length];
		BigInteger remaining = total;
		int available = budget;
		for (int i = 0; i < counts.length && remaining.signum() > 0 && available > 0; i++) {
			BigInteger cap = ceilings.get(i).min(remaining);
			int count = cap.divide(minimum).min(BigInteger.valueOf(available)).intValueExact();
			BigInteger usable = cap.min(maximum.multiply(BigInteger.valueOf(count)));
			if (usable.signum() == 0) {
				continue;
			}
			// 在同一天尽量接近经济批量，同时保证本日分配量可以按选定批次数精确拆出。
			int preferred = unitsForEconomic(usable).min(BigInteger.valueOf(count))
					.max(ceiling(usable, maximum)).intValueExact();
			counts[i] = preferred;
			assigned[i] = usable;
			remaining = remaining.subtract(usable);
			available -= preferred;
		}
		if (remaining.signum() == 0) {
			return quantities(assigned, counts);
		}

		// k 批在一个时段可实现 [k*min, min(时段容量,k*max)] 中的每个整数步长。
		// 上限的边际增量单调递减。逐次选最大增量，就能用给定桶数取得最大可执行总量。
		Arrays.fill(counts, 0);
		var options = new PriorityQueue<>(Comparator.comparing(Gain::quantity).reversed()
				.thenComparingInt(Gain::slot));
		for (int i = 0; i < counts.length; i++) {
			offer(options, i, 0, ceilings.get(i));
		}
		BigInteger capacity = BigInteger.ZERO;
		for (int batch = 0; batch < budget && !options.isEmpty() && capacity.compareTo(total) < 0; batch++) {
			Gain best = options.remove();
			capacity = capacity.add(best.quantity);
			int slot = best.slot;
			counts[slot]++;
			offer(options, slot, counts[slot], ceilings.get(slot));
		}
		remaining = total.min(capacity).subtract(minimum.multiply(BigInteger.valueOf(
				Arrays.stream(counts).sum())));
		for (int i = 0; i < counts.length; i++) {
			BigInteger count = BigInteger.valueOf(counts[i]);
			BigInteger floor = minimum.multiply(count);
			BigInteger extra = ceilings.get(i).min(maximum.multiply(count)).subtract(floor).min(remaining);
			assigned[i] = floor.add(extra);
			remaining = remaining.subtract(extra);
		}
		return quantities(assigned, counts);
	}

	/** 只有当前时段实际容得下下一批的最低数量，才能增加该时段的批数。 */
	private void offer(PriorityQueue<Gain> options, int slot, int count, BigInteger cap) {
		BigInteger used = BigInteger.valueOf(count);
		BigInteger next = used.add(BigInteger.ONE);
		if (minimum.multiply(next).compareTo(cap) <= 0) {
			BigInteger gain = maximum.multiply(next).min(cap).subtract(maximum.multiply(used).min(cap));
			if (gain.signum() > 0) {
				options.add(new Gain(slot, gain));
			}
		}
	}

	private List<List<BigDecimal>> quantities(BigInteger[] assigned, int[] counts) {
		List<List<BigDecimal>> result = new ArrayList<>(counts.length);
		for (int i = 0; i < counts.length; i++) {
			result.add(counts[i] == 0 ? Collections.emptyList() : batches(assigned[i], counts[i]));
		}
		return result;
	}

	private List<BigDecimal> batches(BigInteger remaining, int count) {
		List<BigDecimal> result = new ArrayList<>(count);
		for (int left = count - 1; left >= 0; left--) {
			BigInteger following = BigInteger.valueOf(left);
			BigInteger lower = minimum.max(remaining.subtract(maximum.multiply(following)));
			BigInteger upper = maximum.min(remaining.subtract(minimum.multiply(following)));
			BigInteger units = economic.max(lower).min(upper);
			result.add(amount(units));
			remaining = remaining.subtract(units);
		}
		return List.copyOf(result);
	}

	private BigInteger unitsForEconomic(BigInteger quantity) {
		return new BigDecimal(quantity).divide(new BigDecimal(economic), 0, RoundingMode.HALF_UP).toBigIntegerExact();
	}

	private BigInteger units(BigDecimal value, RoundingMode rounding) {
		return value.divide(step, 0, rounding).toBigIntegerExact();
	}

	private BigInteger ceiling(BigInteger value, BigInteger divisor) {
		return value.add(divisor).subtract(BigInteger.ONE).divide(divisor);
	}

	private BigDecimal amount(BigInteger units) {
		return step.multiply(new BigDecimal(units)).setScale(6, RoundingMode.UNNECESSARY);
	}

	private String text(BigDecimal value) {
		return value.stripTrailingZeros().toPlainString();
	}

	private record Gain(int slot, BigInteger quantity) {
	}
}
