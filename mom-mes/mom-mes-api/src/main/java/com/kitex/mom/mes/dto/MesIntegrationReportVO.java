package com.kitex.mom.mes.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

/**
 * 受控集成报工请求。与普通报工共享业务正文，另允许来源系统提交自己的事件号和发生时刻。
 * 普通节点可沿用仅带永久请求号的协议，动态换码节点必须提供完整的事件依据。
 */
public class MesIntegrationReportVO {

	/** 沿用既有平铺 JSON 字段和普通报工的输入限制，兼容原集成调用方。 */
	@JsonUnwrapped
	@JsonIgnoreProperties({ "sourceEventId", "sourceEventTime" })
	private MesTaskReportVO command = new MesTaskReportVO();

	/** 来源系统在租户内唯一的事件号，重发时沿用原值。 */
	@JsonProperty
	@Schema(description = "来源事件号，与发生时刻成对提交", maxLength = 100)
	private String sourceEventId;

	/** 来源系统记录的本地发生时刻，精确到秒。 */
	@JsonProperty
	@JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
	@Schema(description = "来源事件发生时刻，格式 yyyy-MM-dd HH:mm:ss")
	private LocalDateTime sourceEventTime;

	/** @return 交给统一报工事务的原始命令，触发渠道由集成入口指定 */
	public MesTaskReportVO toCommand() {
		command.setSourceEventId(sourceEventId);
		command.setSourceEventTime(sourceEventTime);
		return command;
	}
}
