package com.kitex.mom.mes.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.orgFilter.FactoryContextHolder;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.mom.mes.dto.MesMoldCycleDTO.Capture;
import com.kitex.mom.mes.dto.MesMoldCycleDTO.Evidence;
import com.kitex.mom.mes.dto.MesMoldRunDTO.Basis;
import com.kitex.mom.mes.entity.MesTaskArrangeEntity;
import com.kitex.mom.mes.mapper.MesMoldCycleMapper;
import com.kitex.mom.mes.mapper.MesMoldRunMapper;
import com.kitex.mom.mes.mapper.MesTaskArrangeMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Objects;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/** 装模加工段的设备模次证据。设备只写计量，产量由实名人员沿原逐穴报工提交。 */
@Service
@RequiredArgsConstructor
public class MesMoldCycleService {

	private final MesMoldCycleMapper cycles;
	private final MesMoldRunMapper runs;
	private final MesTaskArrangeMapper arrangements;
	private final MesMoldRunPreparation preparation;
	private final MesPhysicalTransformCodec codec;
	private final ObjectMapper json;

	/**
	 * 由 IoT 受信投递入口接收设备增量。原号同事实重投返回首次凭证，计量窗口
	 * 与实际工位、设备、模具和加工段一起冻结，避免迟到信号串到换模后的生产。
	 *
	 * @param measurement IoT 原事件中冻结的实际生产段及起止读数依据
	 * @return 已落库的同一采集回执
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
	public Evidence capture(Capture measurement) {
		Long tenant = TenantContextHolder.getTenantId();
		String factory = FactoryContextHolder.getFactoryCode();
		require(measurement != null && tenant != null && tenant > 0 && !TenantContextHolder.getTenantSkip()
				&& !Boolean.TRUE.equals(FactoryContextHolder.getFactorySkip()) && factory != null
				&& !factory.isBlank() && factory.equals(measurement.factoryCode()), "设备模次须绑定实际租户和匹配工厂");
		if (!cycles.installed()) {
			throw new IllegalStateException("当前 MES 尚未启用设备模次采集");
		}
		require(measurement.sourceEventId() != null && measurement.sourceEventId().matches("IOT_EVENT:[1-9][0-9]{0,18}"),
				"缺少 IoT 冻结的原设备事件号");
		codec.code(measurement.deviceCode(), "原采集设备", 100);
		codec.code(measurement.signalCode(), "原模次信号标识", 100);
		String run = codec.code(measurement.runCode(), "实际生产段编号", 100);
		String dispatch = codec.code(measurement.arrangeCode(), "实际派工", 100);
		LocalDateTime from = sourceTime(measurement.measuredFrom());
		LocalDateTime until = sourceTime(measurement.measuredUntil());
		require(until.isAfter(from), "设备模次须提供有效起止读数时间");
		require(measurement.cycles() != null && measurement.cycles() > 0, "实际模次增量须为正整数");

		if (!runs.lock("MES_MOLD_CYCLE_513:EVENT:" + tenant + ":" + measurement.sourceEventId())
				|| !tryLockRun(tenant, factory, run)) {
			throw new IllegalStateException("该设备原事件或生产段正在受理，请保留原号重试");
		}
		var original = document(cycles.bySource(tenant, factory, measurement.sourceEventId()), Evidence.class);
		if (original != null) {
			require(measurement.equals(original.measurement()), "原设备事件号已经用于不同的计量事实");
			return original;
		}

		require(!until.isAfter(LocalDateTime.now()), "实际结束读数晚于当前时间，请核对设备时钟");
		require(runs.runRequest(tenant, factory, run) == null, "本生产段已有原报工，请先核对原账");
		require(cycles.byRun(tenant, factory, run) == null, "本生产段已有设备模次，请按原设备事件核对");
		var matches = arrangements.selectList(new LambdaQueryWrapper<MesTaskArrangeEntity>()
				.select(MesTaskArrangeEntity::getId)
				.eq(MesTaskArrangeEntity::getTenantId, tenant)
				.eq(MesTaskArrangeEntity::getFactoryCode, factory)
				.eq(MesTaskArrangeEntity::getCode, dispatch)
				.last("LIMIT 2"));
		require(matches.size() == 1, "原设备派工未唯一归属本工厂");
		long arrange = matches.get(0).getId();
		var basis = preparation.forCapture(tenant, factory, arrange, measurement, from, until);
		long id = IdWorker.getId();
		var evidence = new Evidence(Long.toString(id), measurement);
		try {
			if (cycles.insert(id, tenant, factory, arrange, measurement.sourceEventId(), run, measurement.deviceCode(),
					from, until, measurement.cycles(), codec.snapshot(cycleBasis(basis)), codec.snapshot(evidence)) != 1) {
				throw new IllegalStateException("设备模次原记录未保存");
			}
		}
		catch (DataAccessException failure) {
			if (NestedExceptionUtils.getMostSpecificCause(failure) instanceof SQLException sql
					&& "P5131".equals(sql.getSQLState())) {
				throw new CheckedException("原采集的设备、计量区间或生产段与已有原账冲突，请核对投递原件", failure);
			}
			throw failure;
		}
		return evidence;
	}

	/** 同一生产段的设备采集和人工报工共用 V4 第 507 节既有锁，避免先后占用竞态。 */
	void lockRun(long tenant, String factory, String run) {
		require(tryLockRun(tenant, factory, run),
				"此生产段正在办理，请保留原号稍后查询");
	}

	private boolean tryLockRun(long tenant, String factory, String run) {
		return runs.lock("MES_MOLD_RUN_507:RUN:" + codec.snapshot(List.of(tenant, factory, run)));
	}

	/** 读取当前派工和实际装模的计量证据，换模停复工后无法把旧记录代入新报工。 */
	Evidence forBasis(Basis basis, String run) {
		if (!cycles.installed()) {
			return null;
		}
		String productionRun = codec.code(run, "实际生产段编号", 100);
		var stored = document(cycles.byRun(Long.parseLong(basis.tenantId()), basis.factoryCode(), productionRun), Stored.class);
		if (stored == null) {
			return null;
		}
		require(cycleBasis(basis).equals(stored.basis()) && stored.evidence() != null,
				"该生产段的设备计量归属另一派工、装模或加工段，请按原设备事件核对");
		return stored.evidence();
	}

	/** 在共同生产段锁内核原采集 ID 和模次数，设备依据迟到时要求终端重新确认。 */
	Evidence forSubmit(Basis basis, String run, String captureId, Integer count) {
		var evidence = forBasis(basis, run);
		if (evidence == null) {
			require(captureId == null, "设备模次原依据已不可用，请按原生产段重新读取");
			return null;
		}
		require(evidence.id().equals(captureId) && Objects.equals(evidence.measurement().cycles(), count),
				"本段已有设备模次，请读取原计量并确认后再提交逐穴报工");
		return evidence;
	}

	/** 老环境返回无采集记录，已保存但损坏的原凭证提示核对。 */
	private <T> T document(String raw, Class<T> type) {
		try {
			return raw == null ? null : json.readValue(raw, type);
		}
		catch (JsonProcessingException failure) {
			throw new CheckedException("设备模次原凭证无法完整读取", failure);
		}
	}

	/** 设备日期绕开应用通用的秒级日期编码，最多使用数据库支持的微秒。 */
	private LocalDateTime sourceTime(String value) {
		require(value != null && value.length() <= 26, "缺少原设备读数时间");
		try {
			LocalDateTime time = LocalDateTime.parse(value);
			require(time.getNano() % 1000 == 0, "原读数时间超过微秒精度");
			return time;
		}
		catch (DateTimeParseException failure) {
			throw new CheckedException("设备读数时间须为工厂本地标准时间", failure);
		}
	}

	/** 模次始终以模计，正式产出单位由原报工确定，采集只冻结其余装模和工程身份。 */
	private ObjectNode cycleBasis(Basis basis) {
		ObjectNode evidence = json.valueToTree(basis);
		evidence.remove("unit");
		return evidence;
	}

	/** 捕获时的实际工程和装模依据，提交方必须消费同一份。 */
	private record Stored(JsonNode basis, Evidence evidence) {
	}
}
