package com.kitex.mom.mes.service.impl;

import com.kitex.mom.mes.dto.MesFurnaceBatchDTO.Command;
import com.kitex.mom.mes.dto.MesFurnaceBatchDTO.Parameter;
import com.kitex.mom.mes.dto.MesFurnaceBatchDTO.Profile;
import com.kitex.mom.mes.dto.MesFurnaceBatchDTO.Reading;
import com.kitex.mom.mes.mapper.MesFurnaceBatchStore.Progress;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/** 同一设备的炉批净运行计时及按冻结标准确认现场读数。 */
@Component
@RequiredArgsConstructor
class MesFurnaceProcess {

	private final MesPhysicalTransformCodec codec;

	/** 操作员在设备上实际确认的程序和版本都必须匹配原规则。 */
	void requireProgram(Command command, Profile profile) {
		require(profile.programCode().equals(command.programCode())
				&& profile.programVersion().equals(command.programVersion()),
				"实际设备程序号或版本与本炉的原发布规则不一致");
	}

	/** 开炉和复工都开始新的计时区间，整批共用原首次开炉时间。 */
	Progress run(Progress old, LocalDateTime now) {
		return new Progress("RUNNING", old.started() == null ? now : old.started(), now, null, old.seconds(),
				null, null, old.readings());
	}

	/** 暂停会关闭本计时区间，暂停时长不计入实际加工。 */
	Progress pause(Progress old, LocalDateTime now, String reason) {
		return new Progress("PAUSED", old.started(), null, null, actualSeconds(old, now), null, reason, old.readings());
	}

	/** 加工完成或中止后进入实卸。短时、超界或异常不会取得合格结果。 */
	Progress end(Progress old, LocalDateTime now, Profile profile, List<Parameter> parameters, Command command,
			boolean aborted, String reason) {
		long seconds = actualSeconds(old, now);
		if (aborted) {
			return new Progress("ENDED", old.started(), null, now, seconds, "FAIL", reason, "[]");
		}
		boolean inRange = allWithin(parameters, command.readings());
		boolean passed = inRange && seconds >= profile.minimumSeconds();
		String outcomeReason = null;
		if (!inRange) {
			outcomeReason = "现场读数超出原工艺范围";
		}
		else if (!passed) {
			outcomeReason = "实际净加工 " + seconds + " 秒，未达到原标准 " + profile.minimumSeconds() + " 秒";
		}
		return new Progress("ENDED", old.started(), null, now, seconds, passed ? "PASS" : "FAIL",
				outcomeReason, codec.snapshot(command.readings()));
	}

	/** 装卸与报工不重算炉次加工时长。 */
	Progress advance(Progress old, String state, String reason) {
		return new Progress(state, old.started(), old.running(), old.ended(), old.seconds(), old.outcome(),
				reason, old.readings());
	}

	/** 运行中只把当前区间加入一次，同一炉的多个来源派工共享该结果。 */
	long actualSeconds(Progress old, LocalDateTime now) {
		if (old.running() == null) {
			return old.seconds();
		}
		require(!now.isBefore(old.running()), "服务器时刻早于加工起点，请核对工厂时钟");
		return Math.addExact(old.seconds(), Duration.between(old.running(), now).getSeconds());
	}

	private boolean allWithin(List<Parameter> parameters, List<Reading> readings) {
		require(readings != null && !parameters.isEmpty() && readings.size() == parameters.size(),
				"须逐项填写本炉全部原标准读数");
		var values = new LinkedHashMap<String, BigDecimal>();
		for (var reading : readings) {
			require(reading != null && reading.identifier() != null && reading.value() != null
					&& reading.value().matches("-?[0-9]{1,20}(\\.[0-9]{1,10})?"),
					"工艺读数须保留实际参数和有效十进制数值");
			require(values.putIfAbsent(reading.identifier(), new BigDecimal(reading.value())) == null,
					"同一个工艺参数不能重复填写");
		}
		boolean accepted = true;
		for (var parameter : parameters) {
			BigDecimal value = values.get(parameter.identifier());
			require(value != null && (!"INTEGER".equals(parameter.dataType()) || value.stripTrailingZeros().scale() <= 0),
					"参数 " + parameter.name() + " 缺实际原读数或精度不符");
			if ((parameter.lower() != null && value.compareTo(new BigDecimal(parameter.lower())) < 0)
					|| (parameter.upper() != null && value.compareTo(new BigDecimal(parameter.upper())) > 0)) {
				accepted = false;
			}
		}
		return accepted;
	}
}
