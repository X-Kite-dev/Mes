package com.kitex.mom.mes.service.impl;

import cn.hutool.json.JSONArray;
import cn.hutool.json.JSONUtil;
import com.kitex.common.core.exception.CheckedException;

import java.util.List;
import java.util.Objects;

/** 退料申请与仓库回执共用的冻结领料归属。空主键表示签收时没有生产领料单。 */
record MesReturnPickingEvidence(Long pickingId, String taskCode) {

	static final String FIELD = "pickingOrigin";

	/** 有序字符串同时参与预览指纹；领料主键按十进制原文保存，空值占位。 */
	static List<String> snapshot(Long pickingId, String taskCode) {
		return List.of(Objects.toString(pickingId, ""), Objects.toString(taskCode, ""));
	}

	/** 旧快照返回 null，已冻结但不完整的归属停止回写，避免按相同单号重新认领。 */
	static MesReturnPickingEvidence read(String snapshot) {
		if (!JSONUtil.isTypeJSONObject(snapshot)) {
			return null;
		}
		var facts = JSONUtil.parseObj(snapshot);
		if (!facts.containsKey(FIELD)) {
			return null;
		}
		if (!(facts.get(FIELD) instanceof JSONArray pair) || pair.size() != 2
				|| !(pair.get(0) instanceof String id) || !(pair.get(1) instanceof String task)) {
			throw new CheckedException("退料申请冻结的领料来源格式不完整");
		}
		try {
			Long pickingId = id.isEmpty() ? null : Long.valueOf(id);
			if (pickingId == null ? !task.isEmpty() : pickingId <= 0 || !pickingId.toString().equals(id)) {
				throw new CheckedException("退料申请冻结的领料主键与工单来源不符");
			}
			return new MesReturnPickingEvidence(pickingId, task);
		} catch (NumberFormatException exception) {
			throw new CheckedException("退料申请冻结的领料主键无效", exception);
		}
	}
}
