package com.kitex.mom.wms.dto;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kitex.common.core.exception.CheckedException;
import com.kitex.mom.wms.dto.WmsOutsourceTerminalHandoverDTO.Command;

import java.sql.SQLException;

import static com.kitex.mom.wms.dto.WmsOutsourceTerminalHandoverDTO.ID_PATTERN;
import static com.kitex.mom.wms.dto.WmsOutsourceTerminalHandoverDTO.REQUEST_PATTERN;

/** 两端共用的原号、正文及 PostgreSQL 账本回证合同。 */
public final class WmsOutsourceTerminalHandoverContract {

	private WmsOutsourceTerminalHandoverContract() {
	}

	/** 拒绝空值、隐式修剪和控制字符，保持扫描值与原请求一致。 */
	public static String code(String value, int max, String label) {
		require(value != null && !value.isBlank() && value.length() <= max && value.equals(value.strip())
				&& value.codePoints().noneMatch(Character::isISOControl), label + "无效，请重新核对");
		return value;
	}

	/** 约束命令、读取和恢复入口使用同一种永久原号。 */
	public static void checkRequest(String requestId) {
		require(requestId != null && requestId.matches(REQUEST_PATTERN), "请使用完整的委外交仓原号");
	}

	/** 长整型身份使用精确文本传输，禁止正负号和溢出。 */
	public static long id(String value) {
		require(value != null && value.matches(ID_PATTERN), "请重新选择实际委外交仓原件");
		try {
			return Long.parseLong(value);
		}
		catch (NumberFormatException exception) {
			throw new CheckedException("委外交仓原件编号超出范围，请刷新后重试");
		}
	}

	/** 只提交本次动作的字段，办理人 ID 由实名上下文写入。 */
	public static ObjectNode body(ObjectMapper json, Command command, long actorId) {
		var body = json.createObjectNode();
		body.put("action", command.action().name());
		body.put("actorId", Long.toString(actorId));
		body.put("warehouseCode", command.warehouseCode());
		put(body, "operationCode", command.operationCode());
		put(body, "resultId", command.resultId());
		put(body, "handoverId", command.handoverId());
		put(body, "siteCode", command.siteCode());
		put(body, "containerCode", command.containerCode());
		put(body, "scanCode", command.scanCode());
		put(body, "reason", command.reason());
		return body;
	}

	/** 只接受真实 JSON 对象，查询无回证时保留空值。 */
	public static ObjectNode decode(ObjectMapper json, String value) {
		if (value == null || "null".equals(value)) {
			return null;
		}
		try {
			if (json.readTree(value) instanceof ObjectNode object) {
				return object;
			}
		}
		catch (JsonProcessingException exception) {
			throw new CheckedException("委外交仓回证读取失败，请保留原号核对", exception);
		}
		throw new CheckedException("委外交仓回证结构不完整，请保留原号核对");
	}

	/** 目标仓、工序和原号由调用入口核对，此处校验原动作回证的最低完整性。 */
	public static ObjectNode checkReceipt(ObjectNode receipt, String requestId) {
		require(receipt != null && requestId.equals(receipt.path("requestId").asText())
				&& receipt.path("status").isTextual(), "未核到本次委外交仓原回证，请保留原号核对");
		id(receipt.path("handoverId").asText());
		return receipt;
	}

	/** 只将专用约束的明确拒绝转成业务信息，其他异常保留给原故障处理。 */
	public static RuntimeException translate(RuntimeException failure) {
		Throwable cause = failure;
		while (!(cause instanceof SQLException) && cause.getCause() != null && cause != cause.getCause()) {
			cause = cause.getCause();
		}
		if (cause instanceof SQLException sql && "23514".equals(sql.getSQLState()) && sql.getMessage() != null) {
			String first = sql.getMessage().lines().findFirst().orElse("");
			String message = first.startsWith("ERROR: ") ? first.substring(7) : first;
			if (message.startsWith("524 ") && message.length() > 4 && message.length() <= 504) {
				return new Rejected(message.substring(4));
			}
		}
		return failure;
	}

	/** 对不完整命令或不可信回证统一中止当前事务。 */
	public static void require(boolean valid, String message) {
		if (!valid) {
			throw new CheckedException(message);
		}
	}

	/** 在原号互斥下确认没有执行本次动作，可向终端返回明确拒绝。 */
	public static final class Rejected extends RuntimeException {

		public Rejected(String message) {
			super(message);
		}
	}

	private static void put(ObjectNode body, String name, String value) {
		if (value != null) {
			body.put(name, value);
		}
	}
}
