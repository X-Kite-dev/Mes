package com.kitex.mom.mes.support;

import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.core.util.R;
import com.kitex.mom.mdm.entity.MdmClassesEntity;
import com.kitex.mom.mes.entity.MesInspectionGenRecordEntity;
import com.kitex.mom.mes.entity.MesInspectionRuleEntity;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;

/**
 * 中检间隔的统一口径。按小时以数据库时间精度计时，按班次以 MDM 返回的实际班次序列为准。
 */
public final class MesPatrolInterval {

    private static final BigDecimal MICROS_PER_HOUR = BigDecimal.valueOf(3_600_000_000L);
    private static final DateTimeFormatter SHIFT_DAY = DateTimeFormatter.ofPattern("uuMMdd")
            .withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter REQUEST_TIME = DateTimeFormatter.ofPattern("uuuuMMddHHmmss");

    private MesPatrolInterval() {
    }

    /** 新规则保存和正式下达共用校验，拒绝无效触发方式和无法表示的间隔。 */
    public static void validate(MesInspectionRuleEntity rule) {
        if ("HOUR".equals(rule.getMethod())) {
            hourMicros(rule.getNum());
        } else if ("SHIFT".equals(rule.getMethod())) {
            shiftCount(rule.getNum());
        } else {
            throw new CheckedException("中检触发方式只能是按小时或按班次");
        }
    }

    /** 从实际排程基准计算到期时间，小数小时按微秒进位以避免提前触发。 */
    public static LocalDateTime nextTime(LocalDateTime base, BigDecimal hours) {
        return base.plus(hourMicros(hours), ChronoUnit.MICROS);
    }

    /** MDM 的序列包含起始班次，因此需要读取间隔数加一条。 */
    public static int shiftCount(BigDecimal interval) {
        requirePositive(interval);
        try {
            return Math.addExact(interval.intValueExact(), 1);
        } catch (ArithmeticException invalid) {
            throw new CheckedException("按班次配置中检时，间隔必须是可用的正整数");
        }
    }

    /** 精确读取目标班次。响应截短或当前班次已变化时保留待处理排程。 */
    public static ShiftSchedule nextShift(R<List<MdmClassesEntity>> response, int count, String expectedBase) {
        List<MdmClassesEntity> shifts = response == null || !response.isOk() ? null : response.getData();
        if (count < 2 || shifts == null || shifts.size() != count) {
            throw new CheckedException("无法取得中检所需的完整班次，请核对工厂班次配置");
        }
        String base = shiftCode(shifts.get(0));
        String next = shiftCode(shifts.get(count - 1));
        if (base == null || base.isBlank() || expectedBase != null && !Objects.equals(expectedBase, base)
                || next == null || next.isBlank() || next.equals(base)) {
            throw new CheckedException("中检目标班次无效，请核对工厂班次配置");
        }
        ShiftSchedule scheduled = schedule(shifts.get(count - 1));
        if (!scheduled.startsAt().isAfter(schedule(shifts.get(0)).startsAt())) {
            throw new CheckedException("中检目标班次必须晚于起始班次");
        }
        return scheduled;
    }

    /** 仅有班次编码的旧排程，使用原班次编码回查开始时刻。 */
    public static ShiftSchedule originalShift(R<List<MdmClassesEntity>> response, String expectedCode) {
        var shifts = response == null || !response.isOk() ? null : response.getData();
        if (expectedCode == null || shifts == null || shifts.size() != 1
                || !expectedCode.equals(shiftCode(shifts.get(0)))) {
            throw new CheckedException("无法核对原中检班次，请核对工厂班次配置");
        }
        return schedule(shifts.get(0));
    }

    /** 系统班次编码的前六位为开始日期。 */
    public static LocalDate shiftDate(String code) {
        if (code == null || code.length() <= 6) {
            throw new CheckedException("中检班次编码缺少实际日期");
        }
        try {
            return LocalDate.parse(code.substring(0, 6), SHIFT_DAY);
        } catch (DateTimeParseException invalid) {
            throw new CheckedException("中检班次编码的日期无效");
        }
    }

    /** 沿用原永久号。班次新增时间字段后，仍以原班次编码识别同一次检验。 */
    public static String requestId(MesInspectionGenRecordEntity schedule) {
        String key = schedule.getNextShift();
        if (key == null || key.isBlank()) {
            key = REQUEST_TIME.format(schedule.getNextTime());
        }
        return "MES_QMS_V2:" + schedule.getProduceTaskCode() + ":MIDDLE:" + key;
    }

    private static ShiftSchedule schedule(MdmClassesEntity shift) {
        if (shift.getStartTime() == null) {
            throw new CheckedException("中检班次缺少开始时刻");
        }
        return new ShiftSchedule(shift.getShiftCode(), shiftDate(shift.getShiftCode()).atTime(shift.getStartTime()));
    }

    /** 班次编码用于原号，开始时刻用于到期比较。 */
    public record ShiftSchedule(String code, LocalDateTime startsAt) {
    }

    private static String shiftCode(MdmClassesEntity shift) {
        return shift == null ? null : shift.getShiftCode();
    }

    private static long hourMicros(BigDecimal hours) {
        requirePositive(hours);
        try {
            long micros = hours.multiply(MICROS_PER_HOUR).setScale(0, RoundingMode.CEILING).longValueExact();
            // 已有中检原号按到期秒生成。同一工序相邻到期不能落在同一秒。
            if (micros < 1_000_000L) {
                throw new CheckedException("按小时配置的中检间隔至少为1秒");
            }
            return micros;
        } catch (ArithmeticException invalid) {
            throw new CheckedException("按小时配置的中检间隔过大");
        }
    }

    private static void requirePositive(BigDecimal interval) {
        if (interval == null || interval.signum() <= 0) {
            throw new CheckedException("中检间隔必须大于0");
        }
    }
}
