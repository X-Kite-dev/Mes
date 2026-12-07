package com.kitex.mom.mes.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.common.data.tenant.TenantContextHolder;
import com.kitex.common.security.util.SecurityUtils;
import com.kitex.mom.mes.dto.MesRouteMoldCavityDTO.Edit;
import com.kitex.mom.mes.dto.MesRouteMoldCavityDTO.State;
import com.kitex.mom.mes.mapper.MesRouteMoldCavityMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.SQLException;
import java.util.Objects;

import static com.kitex.mom.mes.service.impl.MesPhysicalTransformCodec.require;

/** 维护真实路线节点上的布局。正式工单沿原工程发布的快照执行。 */
@Service
@RequiredArgsConstructor
public class MesRouteMoldCavityService {

	private final MesRouteMoldCavityMapper mapper;
	private final MesActualFactoryAccessService access;
	private final MesPhysicalTransformCodec codec;
	private final ObjectMapper json;

	/**
	 * 读取指定工厂的真实绑定和当前布局。
	 *
	 * @param bindingId 原模具绑定 ID 文本
	 * @return 当前草案布局及编辑版本
	 */
	@Transactional(readOnly = true)
	public State read(String bindingId) {
		String factory = access.require("read");
		long id = codec.id(bindingId);
		require(mapper.installed(), "当前环境尚未升级模穴布局");
		return state(mapper.read(TenantContextHolder.getTenantId(), factory, id), bindingId);
	}

	/**
	 * 按实际原节点和布局修订保存，成功回包丢失时允许用同版本同布局查回。
	 *
	 * @param bindingId 原模具绑定 ID 文本
	 * @param edit 首次读到的节点、模具、修订号和完整布局
	 * @return 本次确认的真实修订和生效于下一次工程发布的布局
	 */
	@Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
	public State save(String bindingId, Edit edit) {
		String factory = access.require("write");
		long id = codec.id(bindingId);
		require(mapper.installed(), "当前环境尚未升级模穴布局");
		require(edit != null && edit.expectedRevision() != null && edit.expectedRevision() >= 0
				&& edit.cavities() != null && edit.cavities().size() <= 64, "缺少原布局版本或穴位清单");
		for (var cavity : edit.cavities()) {
			require(cavity != null && cavity.getEnabled() != null, "每个穴位须明确启停状态");
			codec.code(cavity.getCode(), "实际穴位编码", 32);
		}
		String routeNode = codec.code(edit.routeNodeCode(), "原路线节点", 64);
		String mold = codec.code(edit.moldCode(), "原模具编码", 100);
		String actor = SecurityUtils.getUser().getUsername();

		try {
			var result = state(mapper.save(TenantContextHolder.getTenantId(), factory, id, routeNode, mold,
					edit.expectedRevision(), actor, json.writeValueAsString(edit.cavities())), bindingId);
			require(Objects.equals(routeNode, result.routeNodeCode()) && Objects.equals(mold, result.moldCode())
					&& edit.cavities().equals(result.cavities()), "实际落库布局与原模具或提交内容不一致");
			return result;
		}
		catch (JsonProcessingException failure) {
			throw new CheckedException("模穴布局无法完整读取或保存", failure);
		}
		catch (DataAccessException failure) {
			if (NestedExceptionUtils.getMostSpecificCause(failure) instanceof SQLException sql) {
				switch (sql.getSQLState()) {
					case "P5060" -> throw new CheckedException("请录入唯一、有效的穴位编码，并启用至少一穴");
					case "P5061" -> throw new CheckedException("路线节点或模具绑定已变化，请重新读取");
					case "P5062" -> throw new CheckedException("布局已有新版本，请刷新后编辑");
					default -> throw failure;
				}
			}
			throw failure;
		}
	}

	/** 返回文本主键与查询身份一致时才交付实际编辑状态。 */
	private State state(String raw, String bindingId) {
		require(raw != null, "当前工厂未找到原模具绑定");
		try {
			var result = json.readValue(raw, State.class);
			require(result != null && bindingId.equals(result.bindingId()) && result.cavities() != null,
					"原模具布局回执不一致");
			return result;
		}
		catch (JsonProcessingException failure) {
			throw new CheckedException("模穴布局响应无法完整读取", failure);
		}
	}
}
