package com.kitex.mom.qms.dto;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

import java.io.IOException;
import java.util.List;

/** 质检岗按报工登记的实物交接凭证。产量、检验结论和抽样明细仍各自沿原业务单记录。 */
public final class QmsReportHandover {

	private QmsReportHandover() {
	}

	/**
	 * @param requestId 此笔实物点交请求号，相同版本的不同请求不能当成已成功
	 * @param expectedVersion 提交时看到的本报工交接版本，从零开始
	 * @param sourceRequestId 原 MES 报检创建请求号
	 * @param unit 现场核对的生产单位，须与两端原件相同
	 * @param quantity 本次实际交来或退回的正整数数量
	 * @param originalVersion 撤回时指定被退回的交接凭证版本，首次或追加交接时为空
	 * @param reason 撤回原因；交接时可填写备注
	 */
	public record Command(String requestId, @JsonDeserialize(using = CountReader.class) Integer expectedVersion, String sourceRequestId,
			String unit, @JsonDeserialize(using = CountReader.class) Integer quantity,
			@JsonDeserialize(using = CountReader.class) Integer originalVersion, String reason) {
	}

	/** 交接数和流水序号均为整数，阻止 JSON 的小数到整数强制转换。 */
	public static final class CountReader extends JsonDeserializer<Integer> {
		@Override
		public Integer deserialize(JsonParser parser, DeserializationContext context) throws IOException {
			if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
				return context.reportInputMismatch(Integer.class, "实物交接数量和流水序号须为整数");
			}
			return parser.getIntValue();
		}
	}

	/**
	 * @param requestId 办理时提交的永久请求号
	 * @param version 本次操作在该报工、检验任务内的流水序号
	 * @param originalVersion 被撤回的收样序号；为空表示正向交接
	 * @param quantity 本次实际交接数量，以原生产单位计
	 * @param unit 交接时冻结的单位编码
	 * @param remaining 该笔正向交接尚可追溯的实收净量，退回行为空
	 * @param actorId 实际办理人主键文本
	 * @param occurredAt 数据库登记时刻，包含时区
	 * @param reason 办理备注或退回原因
	 */
	public record Entry(String requestId, int version, Integer originalVersion, int quantity, String unit, Integer remaining,
			String actorId, String occurredAt, String reason) {
	}

	/**
	 * @param sourceRequestId 原生产报检请求
	 * @param withdrawalRequestId 现场选择的原撤回流水请求号
	 * @param quantity 车间逐件核对的整笔退回数量
	 * @param unit 该笔实际退回单位
	 */
	public record ReturnCommand(String sourceRequestId, String withdrawalRequestId,
			@JsonDeserialize(using = CountReader.class) Integer quantity, String unit) {
	}

	/**
	 * @param withdrawalVersion 该报工及检验任务内的原撤回序号
	 * @param withdrawalRequestId 原撤回请求号，跨端核对同一笔退件
	 * @param receiverId 车间实际签收人编号
	 * @param receivedAt 原签收时刻，含时区
	 */
	public record ReturnReceipt(int withdrawalVersion, String withdrawalRequestId, String receiverId, String receivedAt) {
	}

	/**
	 * @param tenantId 实际租户
	 * @param factoryCode 实际工厂
	 * @param taskId 原 QMS 检验任务
	 * @param arrangeId 原派工
	 * @param reportId 原报工
	 * @param recordId 原 MES 报检
	 * @param sourceRequestId 原报检创建请求
	 * @param unit 原检验生产单位，历史缺失时为空
	 * @param version 本报工最新交接版本，首次为零
	 * @param received 本报工在该任务内交接减去撤回的净数量
	 * @param batchReceived 整张质检任务全部报工的交接净量
	 * @param batchQuantity 当前检验批量
	 * @param receiveLimit 按原报工与检验批两端核得的当前最多可再交数量；原件暂不可核时为空
	 * @param canReceive 当前任务阶段能否登记实送，提交时另核实 MES 数量及来源
	 * @param canWithdraw 当前任务阶段能否退回尚未投入检验的交接实物
	 * @param entries 本报工交接历史，按版本倒序
	 * @param returnReceipts 本页退件的车间签收，尚未部署签收账时为空值
	 * @param nextBefore 获取更早记录的游标，空表示到末页
	 */
	public record View(String tenantId, String factoryCode, String taskId, String arrangeId, String reportId,
			String recordId, String sourceRequestId, String unit, int version, int received, int batchReceived,
			int batchQuantity, Integer receiveLimit, boolean canReceive, boolean canWithdraw, List<Entry> entries,
			List<ReturnReceipt> returnReceipts, Integer nextBefore) {
	}
}
